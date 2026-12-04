//go:build !linux

package common

import "net"

func SetUDPReadBufferToMax(conn *net.UDPConn) {}
