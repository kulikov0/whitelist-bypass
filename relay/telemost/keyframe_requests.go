package telemost

import (
	"sync"

	"github.com/pion/interceptor"
	"github.com/pion/rtcp"
)

type KeyframeRequestInterceptor struct {
	interceptor.NoOp

	handlerMu sync.Mutex
	handler   func()
}

func NewKeyframeRequestInterceptor() *KeyframeRequestInterceptor {
	return &KeyframeRequestInterceptor{}
}

func (k *KeyframeRequestInterceptor) NewInterceptor(string) (interceptor.Interceptor, error) {
	return k, nil
}

func (k *KeyframeRequestInterceptor) SetHandler(handler func()) {
	k.handlerMu.Lock()
	k.handler = handler
	k.handlerMu.Unlock()
}

func (k *KeyframeRequestInterceptor) RequestKeyframe() {
	k.handlerMu.Lock()
	handler := k.handler
	k.handlerMu.Unlock()
	if handler != nil {
		handler()
	}
}

func (k *KeyframeRequestInterceptor) BindRTCPReader(reader interceptor.RTCPReader) interceptor.RTCPReader {
	return interceptor.RTCPReaderFunc(func(b []byte, attributes interceptor.Attributes) (int, interceptor.Attributes, error) {
		n, readAttributes, err := reader.Read(b, attributes)
		if err != nil {
			return n, readAttributes, err
		}
		if readAttributes == nil {
			readAttributes = make(interceptor.Attributes)
		}
		packets, parseErr := readAttributes.GetRTCPPackets(b[:n])
		if parseErr == nil && requestsKeyframe(packets) {
			k.RequestKeyframe()
		}
		return n, readAttributes, nil
	})
}

func requestsKeyframe(packets []rtcp.Packet) bool {
	for _, packet := range packets {
		switch packet.(type) {
		case *rtcp.PictureLossIndication, *rtcp.FullIntraRequest:
			return true
		}
	}
	return false
}
