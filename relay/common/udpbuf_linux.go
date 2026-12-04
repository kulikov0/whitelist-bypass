//go:build linux

package common

import (
	"math"
	"net"
)

func SetUDPReadBufferToMax(conn *net.UDPConn) {
	conn.SetReadBuffer(math.MaxInt32)
}
