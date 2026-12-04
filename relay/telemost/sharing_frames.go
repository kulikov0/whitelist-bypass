package telemost

import (
	"encoding/binary"
	"math"
	"math/rand/v2"
	"slices"
	"sync"
	"time"

	"whitelist-bypass/relay/common"
	"whitelist-bypass/relay/tunnel"
	"whitelist-bypass/relay/tunnel/rtc"
)

const (
	frameHeaderLen     = 4 + tunnel.WireHeaderLen
	frameSenderLen     = 4
	frameSeqLen        = 4
	frameNackStartLen  = 4
	frameNackCountLen  = 2
	frameNackRangeLen  = frameNackStartLen + frameNackCountLen
	sharingNackHorizon = rtc.NACKMaxRetries * rtc.NACKInterval
)

type SharingFrameSender struct {
	mu      sync.Mutex
	id      uint32
	next    uint32
	history map[uint32][]byte
	sent    []sentFrame
}

type SharingNackTunnel struct {
	tunnel.DataTunnel
	onNack func([]byte)
}

type SharingReorderTunnel struct {
	tunnel.DataTunnel
	logFn func(string, ...any)

	mu              sync.Mutex
	onData          func([]byte)
	started         bool
	sender          uint32
	expected        uint32
	newest          uint32
	pending         map[uint32][]byte
	nacked          map[uint32]nackState
	lastRecovery    time.Duration
	currentRecovery time.Duration
	retry           *time.Timer
}

type sentFrame struct {
	seq    uint32
	sentAt time.Time
}

type nackState struct {
	firstAt time.Time
	lastAt  time.Time
}

func NewSharingFrameSender() *SharingFrameSender {
	return &SharingFrameSender{
		id:      rand.Uint32(),
		next:    rand.Uint32(),
		history: make(map[uint32][]byte),
	}
}

func (s *SharingFrameSender) Wrap(data []byte) []byte {
	now := time.Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	for len(s.sent) > 0 && now.Sub(s.sent[0].sentAt) > sharingNackHorizon {
		delete(s.history, s.sent[0].seq)
		s.sent = s.sent[1:]
	}
	seq := s.next
	s.next++
	var label [frameSenderLen + frameSeqLen]byte
	binary.BigEndian.PutUint32(label[:frameSenderLen], s.id)
	binary.BigEndian.PutUint32(label[frameSenderLen:], seq)
	frame := slices.Concat(data, tunnel.EncodeFrame(tunnel.ControlConnID, tunnel.MsgFrameSeq, label[:]))
	s.history[seq] = frame
	s.sent = append(s.sent, sentFrame{seq: seq, sentAt: now})
	return frame
}

func (s *SharingFrameSender) Missing(nack []byte) [][]byte {
	s.mu.Lock()
	defer s.mu.Unlock()
	var frames [][]byte
	for len(nack) >= frameNackRangeLen {
		start := binary.BigEndian.Uint32(nack)
		count := binary.BigEndian.Uint16(nack[frameNackStartLen:])
		nack = nack[frameNackRangeLen:]
		for offset := range uint32(count) {
			if frame, ok := s.history[start+offset]; ok {
				frames = append(frames, frame)
			}
		}
	}
	return frames
}

func NewSharingNackTunnel(inner tunnel.DataTunnel, onNack func([]byte)) *SharingNackTunnel {
	return &SharingNackTunnel{DataTunnel: inner, onNack: onNack}
}

func (t *SharingNackTunnel) SetOnData(fn func([]byte)) {
	if fn == nil {
		t.DataTunnel.SetOnData(nil)
		return
	}
	t.DataTunnel.SetOnData(func(data []byte) {
		if nack, ok := controlPayload(data, tunnel.MsgFrameNack); ok {
			t.onNack(nack)
			return
		}
		fn(data)
	})
}

func NewSharingReorderTunnel(inner tunnel.DataTunnel, logFn func(string, ...any)) *SharingReorderTunnel {
	t := &SharingReorderTunnel{
		DataTunnel: inner,
		logFn:      logFn,
		pending:    make(map[uint32][]byte),
		nacked:     make(map[uint32]nackState),
	}
	inner.SetOnData(t.handleData)
	return t
}

func (t *SharingReorderTunnel) SetOnData(fn func([]byte)) {
	t.mu.Lock()
	t.onData = fn
	t.mu.Unlock()
}

func (t *SharingReorderTunnel) handleData(data []byte) {
	sender, seq, frame, sequenced := splitFrameSeq(data)
	t.mu.Lock()
	if !sequenced {
		onData := t.onData
		t.mu.Unlock()
		if onData != nil {
			onData(data)
		}
		return
	}
	missing := t.push(sender, seq, frame, time.Now())
	t.mu.Unlock()
	t.sendNack(missing)
}

func (t *SharingReorderTunnel) push(sender, seq uint32, frame []byte, now time.Time) []uint32 {
	if !t.started || sender != t.sender {
		if t.started {
			t.releaseAll()
		}
		t.started = true
		t.sender = sender
		t.expected = seq
		t.newest = seq - 1
	}
	if int32(seq-t.expected) < 0 {
		return nil
	}
	var missing []uint32
	if int32(seq-t.newest) > 0 {
		for gap := t.newest + 1; gap != seq; gap++ {
			t.nacked[gap] = nackState{firstAt: now, lastAt: now}
			missing = append(missing, gap)
		}
		t.newest = seq
	}
	if state, wasNacked := t.nacked[seq]; wasNacked {
		t.currentRecovery = max(t.currentRecovery, now.Sub(state.firstAt))
	}
	t.pending[seq] = frame
	t.drain()
	if len(t.nacked) == 0 && t.currentRecovery > 0 {
		t.lastRecovery = t.currentRecovery
		t.currentRecovery = 0
	}
	t.armRetry()
	return missing
}

func (t *SharingReorderTunnel) drain() {
	for {
		frame, ok := t.pending[t.expected]
		if !ok {
			return
		}
		delete(t.pending, t.expected)
		delete(t.nacked, t.expected)
		if t.onData != nil && len(frame) > 0 {
			t.onData(frame)
		}
		t.expected++
	}
}

func (t *SharingReorderTunnel) releaseAll() {
	if len(t.nacked) > 0 {
		t.logFn("telemost: sharing sender changed, %d frames lost", len(t.nacked))
	}
	for len(t.pending) > 0 {
		t.skipTo(t.oldestPending())
		t.drain()
	}
	clear(t.nacked)
}

func (t *SharingReorderTunnel) skipTo(target uint32) {
	for seq := range t.nacked {
		if int32(target-seq) > 0 {
			delete(t.nacked, seq)
		}
	}
	t.expected = target
}

func (t *SharingReorderTunnel) oldestPending() uint32 {
	oldest := t.expected
	closest := uint32(math.MaxUint32)
	for seq := range t.pending {
		if distance := seq - t.expected; distance < closest {
			closest = distance
			oldest = seq
		}
	}
	return oldest
}

func (t *SharingReorderTunnel) retryInterval() time.Duration {
	return max(rtc.NACKInterval, t.lastRecovery, t.currentRecovery)
}

func (t *SharingReorderTunnel) armRetry() {
	if len(t.nacked) == 0 || t.retry != nil {
		return
	}
	t.retry = time.AfterFunc(t.retryInterval(), t.retryNacks)
}

func (t *SharingReorderTunnel) retryNacks() {
	t.mu.Lock()
	t.retry = nil
	now := time.Now()
	if state, ok := t.nacked[t.expected]; ok && now.Sub(state.firstAt) >= sharingNackHorizon {
		target := t.oldestPending()
		t.logFn("telemost: sharing frames %d-%d lost after %s of nacks", t.expected, target-1, sharingNackHorizon)
		t.skipTo(target)
		t.drain()
	}
	interval := t.retryInterval()
	var missing []uint32
	for seq, state := range t.nacked {
		if now.Sub(state.lastAt) < interval {
			continue
		}
		state.lastAt = now
		t.nacked[seq] = state
		missing = append(missing, seq)
	}
	t.armRetry()
	t.mu.Unlock()
	t.sendNack(missing)
}

func (t *SharingReorderTunnel) sendNack(missing []uint32) {
	if len(missing) == 0 {
		return
	}
	slices.Sort(missing)
	var payload []byte
	for index := 0; index < len(missing); {
		start := missing[index]
		count := 1
		for index+count < len(missing) && missing[index+count] == start+uint32(count) && count < math.MaxUint16 {
			count++
		}
		payload = binary.BigEndian.AppendUint32(payload, start)
		payload = binary.BigEndian.AppendUint16(payload, uint16(count))
		index += count
	}
	if common.Debug {
		t.logFn("telemost: sharing nack %d frames from seq %d", len(missing), missing[0])
	}
	chunkLen := common.VP8BufSize / frameNackRangeLen * frameNackRangeLen
	for len(payload) > 0 {
		chunk := payload[:min(chunkLen, len(payload))]
		payload = payload[len(chunk):]
		t.DataTunnel.SendData(tunnel.EncodeFrame(tunnel.ControlConnID, tunnel.MsgFrameNack, chunk))
	}
}

func controlPayload(data []byte, msgType byte) ([]byte, bool) {
	if len(data) < frameHeaderLen || int(binary.BigEndian.Uint32(data[0:4]))+4 != len(data) {
		return nil, false
	}
	if binary.BigEndian.Uint32(data[4:8]) != tunnel.ControlConnID || data[8] != msgType {
		return nil, false
	}
	return data[frameHeaderLen:], true
}

func splitFrameSeq(data []byte) (uint32, uint32, []byte, bool) {
	offset := 0
	for len(data)-offset >= frameHeaderLen {
		end := offset + 4 + int(binary.BigEndian.Uint32(data[offset:offset+4]))
		if end-offset < frameHeaderLen || end > len(data) {
			return 0, 0, nil, false
		}
		if end == len(data) {
			label, ok := controlPayload(data[offset:], tunnel.MsgFrameSeq)
			if !ok || len(label) != frameSenderLen+frameSeqLen {
				return 0, 0, nil, false
			}
			return binary.BigEndian.Uint32(label), binary.BigEndian.Uint32(label[frameSenderLen:]), data[:offset], true
		}
		offset = end
	}
	return 0, 0, nil, false
}
