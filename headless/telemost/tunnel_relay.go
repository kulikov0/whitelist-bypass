package main

import (
	"fmt"
	"log"
	"math/rand/v2"
	"sync"
	"sync/atomic"
	"time"

	"whitelist-bypass/relay/common"
	tmapi "whitelist-bypass/relay/telemost"
	"whitelist-bypass/relay/tunnel"
	"whitelist-bypass/relay/tunnel/rtc"

	"github.com/kulikov0/headless-client/webrtc"
	"github.com/pion/rtp"
	"github.com/pion/rtp/codecs"
)

const (
	sharingRTPMTU                   = 1000
	sharingVP8PT                    = 96
	sharingClockRate                = 90000
	sharingTransportSeqExtID        = 1
	sharingVP8HeaderDefaultSize     = 1
	sharingVP8MetaReserve           = 1
	sharingVP8Extended              = 0x80
	sharingVP8StartOfPartition      = 0x10
	sharingVP8ExtensionFields       = 0xE0
	sharingVP8LongPictureID         = 0x80
	sharingVP8PictureIDMask         = 0x7FFF
	sharingVP8BaseTemporalLayer     = 0
	sharingVP8ShortPictureIDReserve = 2
	sharingVP8LongPictureIDReserve  = 3
	sharingVP8PictureIDLimit        = 0x80
)

type SFURelay struct {
	pubPC        *webrtc.PeerConnection
	subPC        *webrtc.PeerConnection
	pubRemoteSet bool
	subRemoteSet bool
	pubPending   []webrtc.ICECandidateInit
	subPending   []webrtc.ICECandidateInit
	mu           sync.Mutex

	sampleTrack   *webrtc.TrackLocalStaticSample
	tun           *rtc.VP8DataTunnel
	mt            *rtc.MultiTrackTunnel
	delivered     tunnel.DataTunnel
	obf           *tunnel.TunnelObfuscator
	OnConnected   func(tunnel.DataTunnel)
	OnPubReady    func()
	OnPeerRestart func()
	OnPubICE      func(*webrtc.ICECandidate)
	OnSubICE      func(*webrtc.ICECandidate)

	sharingDC     *webrtc.DataChannel
	resendSharing func([]byte)

	keyframeRequests *tmapi.KeyframeRequestInterceptor

	readBufSize  int
	tunFired     bool
	rawDelivered atomic.Bool
}

type sharingDCSink struct {
	dc            *webrtc.DataChannel
	mu            sync.Mutex
	ssrc          uint32
	sequence      uint16
	baseTimestamp uint32
	pictureID     uint16
	tl0PicIdx     uint8

	startedAt time.Time
}

func (r *SFURelay) SetObfuscator(o *tunnel.TunnelObfuscator) { r.obf = o }

func NewSFURelay() *SFURelay {
	return &SFURelay{}
}

func newSharingDCSink(dc *webrtc.DataChannel) *sharingDCSink {
	return &sharingDCSink{
		dc:            dc,
		ssrc:          rand.Uint32(),
		sequence:      uint16(rand.Uint32()),
		baseTimestamp: rand.Uint32(),
	}
}

func (s *sharingDCSink) sendFrame(frame []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	if s.startedAt.IsZero() {
		s.startedAt = now
	}
	timestamp := s.baseTimestamp + uint32(uint64(now.Sub(s.startedAt).Seconds()*sharingClockRate))
	payloads := s.vp8Payloads(frame)
	for i, payload := range payloads {
		packet := rtp.Packet{
			Header: rtp.Header{
				Version:        2,
				Marker:         i == len(payloads)-1,
				PayloadType:    sharingVP8PT,
				SequenceNumber: s.sequence,
				Timestamp:      timestamp,
				SSRC:           s.ssrc,
			},
			Payload: payload,
		}
		if err := packet.Header.SetExtension(sharingTransportSeqExtID, []byte{byte(s.sequence >> 8), byte(s.sequence)}); err != nil {
			return err
		}
		s.sequence++
		raw, err := packet.Marshal()
		if err != nil {
			return err
		}
		if err := s.dc.Send(raw); err != nil {
			return err
		}
	}
	s.pictureID = (s.pictureID + 1) & sharingVP8PictureIDMask
	s.tl0PicIdx++
	return nil
}

func (s *sharingDCSink) vp8Payloads(frame []byte) [][]byte {
	pictureID := []byte{byte(s.pictureID)}
	pictureIDReserve := sharingVP8ShortPictureIDReserve
	if s.pictureID >= sharingVP8PictureIDLimit {
		pictureID = []byte{byte(s.pictureID>>8) | sharingVP8LongPictureID, byte(s.pictureID)}
		pictureIDReserve = sharingVP8LongPictureIDReserve
	}
	chunkSize := sharingRTPMTU - (sharingVP8HeaderDefaultSize + pictureIDReserve + sharingVP8MetaReserve)
	var payloads [][]byte
	for offset := 0; offset < len(frame); offset += chunkSize {
		chunk := frame[offset:min(offset+chunkSize, len(frame))]
		first := byte(sharingVP8Extended)
		if offset == 0 {
			first |= sharingVP8StartOfPartition
		}
		payload := append([]byte{first, sharingVP8ExtensionFields}, pictureID...)
		payload = append(payload, s.tl0PicIdx, sharingVP8BaseTemporalLayer)
		payload = append(payload, chunk...)
		payloads = append(payloads, payload)
	}
	return payloads
}

func (r *SFURelay) AddSharingDataChannel() error {
	if r.pubPC == nil {
		return fmt.Errorf("pub PC nil")
	}
	unordered := false
	dc, err := r.pubPC.CreateDataChannel("sharing", &webrtc.DataChannelInit{Ordered: &unordered})
	if err != nil {
		return err
	}
	r.sharingDC = dc
	sink := newSharingDCSink(dc)
	keyframe := func() []byte {
		return r.obf.EncodeKeepalive(0)
	}
	dc.OnOpen(func() {
		log.Printf("[ss] creator 'sharing' DC open, registering screenshare sub-tunnel")
		sink.sendFrame(keyframe())
		sub := rtc.NewVP8DataTunnel(nil, r.obf, log.Printf)
		sub.SetKeyframeOnRequest()
		sub.WriteFrame = sink.sendFrame
		frames := tmapi.NewSharingFrameSender()
		sub.WrapData = func(data []byte) []byte {
			if !r.rawDelivered.Load() {
				return data
			}
			return frames.Wrap(data)
		}
		r.mu.Lock()
		r.resendSharing = func(nack []byte) {
			missing := frames.Missing(nack)
			if common.Debug {
				log.Printf("[ss] resending %d sharing frames on nack", len(missing))
			}
			go func() {
				for _, frame := range missing {
					sub.Resend(frame)
				}
			}()
		}
		r.mu.Unlock()
		if r.mt == nil {
			return
		}
		r.mt.AddSubTunnel(sub)
		log.Printf("[ss] screenshare sub-tunnel live, tracks=%d", r.mt.SubTunnelCount())
	})
	dc.OnClose(func() { log.Printf("[ss] creator 'sharing' DC closed") })
	dc.OnError(func(e error) { log.Printf("[ss] creator 'sharing' DC error: %v", e) })
	dc.OnMessage(func(m webrtc.DataChannelMessage) {
		if len(m.Data) >= 2 && m.Data[0]&0xC0 == 0x80 && m.Data[1] >= 200 && m.Data[1] <= 206 {
			if m.Data[1] == 206 {
				if common.Debug {
					log.Printf("[ss] sharing keyframe request buffered=%d", dc.BufferedAmount())
				}
				sink.sendFrame(keyframe())
			}
		}
	})
	return nil
}

func (r *SFURelay) RemoveSharingDataChannel() {
	if r.mt != nil {
		r.mt.RemoveLastSubTunnel()
	}
	r.mu.Lock()
	r.resendSharing = nil
	r.mu.Unlock()
	if r.sharingDC != nil {
		r.sharingDC.Close()
		r.sharingDC = nil
	}
}

func (r *SFURelay) Init(iceServers []webrtc.ICEServer) error {
	config := webrtc.Configuration{ICEServers: iceServers}

	r.keyframeRequests = tmapi.NewKeyframeRequestInterceptor()
	pubPC, err := tmapi.NewPeerConnection(config, r.keyframeRequests)
	if err != nil {
		return err
	}
	r.pubPC = pubPC

	sampleTrack, _ := webrtc.NewTrackLocalStaticSample(
		webrtc.RTPCodecCapability{MimeType: webrtc.MimeTypeVP8},
	)
	r.sampleTrack = sampleTrack

	audioTrack, _ := webrtc.NewTrackLocalStaticRTP(
		webrtc.RTPCodecCapability{MimeType: webrtc.MimeTypeOpus},
	)
	pubPC.AddTransceiverFromTrack(audioTrack, webrtc.RTPTransceiverInit{Direction: webrtc.RTPTransceiverDirectionSendonly})
	videoTr, _ := pubPC.AddTransceiverFromTrack(sampleTrack, webrtc.RTPTransceiverInit{Direction: webrtc.RTPTransceiverDirectionSendonly})
	if videoTr != nil {
		go rtc.DrainSenderRTCP(videoTr.Sender())
	}

	pubPC.OnICECandidate(func(cand *webrtc.ICECandidate) {
		if cand == nil || r.OnPubICE == nil {
			return
		}
		r.OnPubICE(cand)
	})

	pubPC.OnConnectionStateChange(func(state webrtc.PeerConnectionState) {
		log.Printf("[pub] connection state: %s", state.String())
		if state == webrtc.PeerConnectionStateConnected {
			if r.tun == nil {
				log.Println("[relay] starting VP8 publish tunnel on pub PC connected")
				r.tun = rtc.NewVP8DataTunnel(r.sampleTrack, r.obf, log.Printf)
				r.tun.SetKeyframeOnRequest()
				r.keyframeRequests.SetHandler(r.tun.RequestKeyframe)
				r.tun.Start(0, 0)
				r.tunFired = false
				r.mt = rtc.NewMultiTrackTunnel([]*rtc.VP8DataTunnel{r.tun})
				r.mt.SetOnData(func(payload []byte) { r.activate(r.mt, payload) })
			}
			if r.OnPubReady != nil {
				r.OnPubReady()
			}
		}
	})

	subPC, err := tmapi.NewPeerConnection(config, nil)
	if err != nil {
		pubPC.Close()
		return err
	}
	r.subPC = subPC

	subPC.OnICECandidate(func(cand *webrtc.ICECandidate) {
		if cand == nil || r.OnSubICE == nil {
			return
		}
		r.OnSubICE(cand)
	})

	subPC.OnConnectionStateChange(func(state webrtc.PeerConnectionState) {
		log.Printf("[sub] connection state: %s", state.String())
	})

	subPC.OnTrack(func(track *webrtc.TrackRemote, receiver *webrtc.RTPReceiver) {
		log.Printf("[sub] remote track: %s", track.Codec().MimeType)
		go r.readTrack(track)
	})

	log.Printf("[relay] pub+sub PCs created (%d ICE servers)", len(iceServers))
	return nil
}

func (r *SFURelay) RequestKeyframe() {
	r.keyframeRequests.RequestKeyframe()
}

func (r *SFURelay) activate(mt *rtc.MultiTrackTunnel, payload []byte) {
	r.mu.Lock()
	if r.tunFired {
		r.mu.Unlock()
		return
	}
	r.tunFired = true
	r.mu.Unlock()

	var delivered tunnel.DataTunnel = tmapi.NewSharingNackTunnel(mt, r.handleSharingNack)
	useKCP := false
	if !tunnel.LooksLikeRelayFrame(payload) {
		delivered = rtc.NewMultiTrackKCPTunnel(mt, log.Printf)
		useKCP = true
		log.Println("[relay] per-track kcp reliability active over video tunnel")
	}
	log.Printf("[relay] auto-detected active tunnel: %T", delivered)
	r.mu.Lock()
	r.delivered = delivered
	r.mu.Unlock()
	r.rawDelivered.Store(!useKCP)
	if r.OnConnected != nil {
		r.OnConnected(delivered)
	}
	if useKCP {
		if kcptun, ok := delivered.(*rtc.MultiTrackKCPTunnel); ok {
			kcptun.InjectSegment(payload)
		}
	} else {
		mt.DeliverData(payload)
	}
}

func (r *SFURelay) handleSharingNack(nack []byte) {
	r.mu.Lock()
	resend := r.resendSharing
	r.mu.Unlock()
	if resend != nil {
		resend(nack)
	}
}

func (r *SFURelay) resetForNewPeer() {
	r.mu.Lock()
	r.tunFired = false
	mt := r.mt
	old := r.delivered
	r.delivered = nil
	r.mu.Unlock()
	r.rawDelivered.Store(false)
	if kcp, ok := old.(*rtc.MultiTrackKCPTunnel); ok {
		kcp.StopLayer()
	}
	if mt != nil {
		mt.SetOnData(func(payload []byte) { r.activate(mt, payload) })
	}
}

func (r *SFURelay) CreatePubOffer() (webrtc.SessionDescription, error) {
	offer, err := r.pubPC.CreateOffer(nil)
	if err != nil {
		return offer, err
	}
	if err := r.pubPC.SetLocalDescription(offer); err != nil {
		return offer, err
	}
	offer.SDP = tmapi.MungeSDPAddVideoContent(offer.SDP)
	return offer, nil
}

func (r *SFURelay) SetPubAnswer(sdp string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	err := r.pubPC.SetRemoteDescription(webrtc.SessionDescription{
		Type: webrtc.SDPTypeAnswer, SDP: sdp,
	})
	if err != nil {
		return err
	}
	r.pubRemoteSet = true
	for _, cand := range r.pubPending {
		r.pubPC.AddICECandidate(cand)
	}
	r.pubPending = nil
	return nil
}

func (r *SFURelay) SetSubOffer(sdp string) (webrtc.SessionDescription, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	err := r.subPC.SetRemoteDescription(webrtc.SessionDescription{
		Type: webrtc.SDPTypeOffer, SDP: sdp,
	})
	if err != nil {
		return webrtc.SessionDescription{}, err
	}
	r.subRemoteSet = true
	for _, cand := range r.subPending {
		r.subPC.AddICECandidate(cand)
	}
	r.subPending = nil

	answer, err := r.subPC.CreateAnswer(nil)
	if err != nil {
		return answer, err
	}
	r.subPC.SetLocalDescription(answer)
	return answer, nil
}

func (r *SFURelay) AddPubICECandidate(cand webrtc.ICECandidateInit) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if !r.pubRemoteSet {
		r.pubPending = append(r.pubPending, cand)
		return
	}
	r.pubPC.AddICECandidate(cand)
}

func (r *SFURelay) AddSubICECandidate(cand webrtc.ICECandidateInit) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if !r.subRemoteSet {
		r.subPending = append(r.subPending, cand)
		return
	}
	r.subPC.AddICECandidate(cand)
}

func (r *SFURelay) CreatePubRenegotiate() (webrtc.SessionDescription, error) {
	offer, err := r.pubPC.CreateOffer(&webrtc.OfferOptions{ICERestart: false})
	if err != nil {
		return offer, err
	}
	err = r.pubPC.SetLocalDescription(offer)
	if err != nil {
		return offer, err
	}
	offer.SDP = tmapi.MungeSDPAddVideoContent(offer.SDP)
	r.mu.Lock()
	r.pubRemoteSet = false
	r.pubPending = nil
	r.mu.Unlock()
	return offer, nil
}

func (r *SFURelay) Close() {
	if r.tun != nil {
		r.tun.Stop()
		r.tun = nil
	}
	if r.pubPC != nil {
		r.pubPC.Close()
		r.pubPC = nil
	}
	if r.subPC != nil {
		r.subPC.Close()
		r.subPC = nil
	}
}

func (r *SFURelay) readTrack(track *webrtc.TrackRemote) {
	if track.Codec().MimeType != webrtc.MimeTypeVP8 {
		buf := make([]byte, common.UDPBufSize)
		for {
			if _, _, err := track.Read(buf); err != nil {
				return
			}
		}
	}

	var vp8Pkt codecs.VP8Packet
	var frameBuf []byte
	var lastSeq uint16
	var haveLastSeq bool
	frameValid := false
	var recvCount int
	bufSz := r.readBufSize
	if bufSz <= 0 {
		bufSz = common.RTPBufSize
	}
	reorderer := rtc.NewRTPReorderer()
	buf := make([]byte, bufSz)
	for {
		n, _, err := track.Read(buf)
		if err != nil {
			return
		}
		packet := &rtp.Packet{}
		if packet.Unmarshal(append([]byte(nil), buf[:n]...)) != nil {
			continue
		}
		for _, pkt := range reorderer.Push(packet, time.Now()) {
			if haveLastSeq && pkt.SequenceNumber != lastSeq+1 {
				frameValid = false
				frameBuf = frameBuf[:0]
			}
			lastSeq = pkt.SequenceNumber
			haveLastSeq = true

			vp8Payload, err := vp8Pkt.Unmarshal(pkt.Payload)
			if err != nil {
				frameValid = false
				frameBuf = frameBuf[:0]
				continue
			}
			if vp8Pkt.S == 1 {
				frameBuf = frameBuf[:0]
				frameValid = true
			}
			if !frameValid {
				continue
			}
			frameBuf = append(frameBuf, vp8Payload...)
			if !pkt.Marker {
				continue
			}
			recvCount++
			if common.Debug && (recvCount <= 3 || recvCount%200 == 0) {
				log.Printf("[video] recv vp8 frame #%d %d bytes", recvCount, len(frameBuf))
			}

			res := r.obf.Decode(frameBuf)
			frameBuf = frameBuf[:0]
			frameValid = false

			if !res.HasFrame || res.SelfEcho {
				continue
			}
			if res.PeerRestart {
				log.Printf("[video] peer restart detected, new epoch=0x%08x", res.PeerEpoch)
				r.resetForNewPeer()
				if r.OnPeerRestart != nil {
					r.OnPeerRestart()
				}
			}
			if res.Keepalive || len(res.Payload) == 0 {
				continue
			}
			if r.tun != nil && r.tun.OnData != nil {
				r.tun.OnData(res.Payload)
			}
		}
	}
}
