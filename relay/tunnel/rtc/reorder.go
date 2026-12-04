package rtc

import (
	"time"

	"github.com/pion/rtp"
)

const (
	NACKInterval   = 100 * time.Millisecond
	NACKWindow     = 512
	NACKMaxRetries = 100
)

type RTPReorderer struct {
	started  bool
	expected uint16
	pending  map[uint16]pendingPacket
	skipped  map[uint16]time.Time
	fills    map[uint16]time.Duration
}

type pendingPacket struct {
	packet    *rtp.Packet
	arrivedAt time.Time
}

func NewRTPReorderer() *RTPReorderer {
	return &RTPReorderer{
		pending: make(map[uint16]pendingPacket),
		skipped: make(map[uint16]time.Time),
		fills:   make(map[uint16]time.Duration),
	}
}

func (r *RTPReorderer) Push(packet *rtp.Packet, now time.Time) []*rtp.Packet {
	seq := packet.SequenceNumber
	if !r.started {
		r.started = true
		r.expected = seq
	}
	ahead := seq - r.expected
	if ahead >= 0x8000 {
		gapStart, wasSkipped := r.skipped[seq]
		if !wasSkipped {
			return nil
		}
		delete(r.skipped, seq)
		r.recordFill(seq, now.Sub(gapStart))
		return []*rtp.Packet{packet}
	}
	var ordered []*rtp.Packet
	if ahead >= NACKWindow {
		ordered = r.releaseAll()
		r.expected = seq
	}
	if seq == r.expected && len(r.pending) > 0 {
		r.recordFill(seq, now.Sub(r.gapStart()))
	}
	if _, seen := r.pending[seq]; !seen {
		r.pending[seq] = pendingPacket{packet: packet, arrivedAt: now}
	}
	ordered = append(ordered, r.drain()...)
	for len(r.pending) > 0 {
		gapStart := r.gapStart()
		if now.Sub(gapStart) < r.wait() {
			break
		}
		r.skipTo(r.oldestPending(), gapStart)
		ordered = append(ordered, r.drain()...)
	}
	return ordered
}

func (r *RTPReorderer) gapStart() time.Time {
	return r.pending[r.oldestPending()].arrivedAt
}

func (r *RTPReorderer) wait() time.Duration {
	var slowestFill time.Duration
	for _, fill := range r.fills {
		if fill > slowestFill {
			slowestFill = fill
		}
	}
	return min(slowestFill+2*NACKInterval, NACKMaxRetries*NACKInterval)
}

func (r *RTPReorderer) recordFill(seq uint16, elapsed time.Duration) {
	r.fills[seq] = elapsed
	for filled := range r.fills {
		if r.expected-filled > NACKWindow {
			delete(r.fills, filled)
		}
	}
}

func (r *RTPReorderer) skipTo(target uint16, gapStart time.Time) {
	for seq := r.expected; seq != target; seq++ {
		r.skipped[seq] = gapStart
	}
	r.expected = target
	for seq := range r.skipped {
		if r.expected-seq > NACKWindow {
			delete(r.skipped, seq)
		}
	}
}

func (r *RTPReorderer) drain() []*rtp.Packet {
	var ordered []*rtp.Packet
	for {
		pending, ok := r.pending[r.expected]
		if !ok {
			return ordered
		}
		delete(r.pending, r.expected)
		ordered = append(ordered, pending.packet)
		r.expected++
	}
}

func (r *RTPReorderer) oldestPending() uint16 {
	oldest := r.expected
	closest := uint16(0xFFFF)
	for seq := range r.pending {
		if distance := seq - r.expected; distance < closest {
			closest = distance
			oldest = seq
		}
	}
	return oldest
}

func (r *RTPReorderer) releaseAll() []*rtp.Packet {
	var ordered []*rtp.Packet
	for len(r.pending) > 0 {
		r.expected = r.oldestPending()
		ordered = append(ordered, r.drain()...)
	}
	return ordered
}
