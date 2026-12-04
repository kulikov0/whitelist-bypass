package common

import (
	"net"

	"github.com/pion/transport/v4"
)

type ReadBufferNet struct {
	transport.Net
}

func (n *ReadBufferNet) ListenPacket(network string, address string) (net.PacketConn, error) {
	conn, err := n.Net.ListenPacket(network, address)
	if err != nil {
		return nil, err
	}
	if udpConn, ok := conn.(*net.UDPConn); ok {
		SetUDPReadBufferToMax(udpConn)
	}
	return conn, nil
}

func (n *ReadBufferNet) ListenUDP(network string, locAddr *net.UDPAddr) (transport.UDPConn, error) {
	conn, err := n.Net.ListenUDP(network, locAddr)
	if err != nil {
		return nil, err
	}
	if udpConn, ok := conn.(*net.UDPConn); ok {
		SetUDPReadBufferToMax(udpConn)
	}
	return conn, nil
}
