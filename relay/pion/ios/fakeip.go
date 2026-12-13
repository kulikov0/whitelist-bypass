package ios

import (
	"encoding/binary"
	"fmt"
	"net/netip"
	"strings"

	"whitelist-bypass/relay/pion/proxyroutes"
)

// LoadProxyRoutes принимает файл правил. Строки не из прокси, домены звонка и слишком широкие сети отбрасываются.
func LoadProxyRoutes(text string) error {
	return proxyroutes.Load(text)
}

// ProxyMatchDomains — имена, чьи DNS-запросы надо забирать в туннель.
func ProxyMatchDomains() string {
	return proxyroutes.MatchDomains()
}

// ProxyIPv4CIDRs — сети, которые туннель забирает: подставной диапазон и IP из правил.
func ProxyIPv4CIDRs() string {
	return proxyroutes.IPv4CIDRs()
}

// ProxyDNSAddress — адрес, на который iOS шлёт DNS только для имён из правил.
func ProxyDNSAddress() string {
	return proxyroutes.DNSAddress()
}

func lookupFake(ip netip.Addr) (string, bool) {
	return proxyroutes.LookupFake(ip)
}

func assignFake(host string) (netip.Addr, error) {
	return proxyroutes.AssignFake(host)
}

// ReplyDNS отвечает подставным адресом на запрос имени из правил.
// Чужое имя и не-DNS пакеты не отвечаются, чтобы белый адрес не ушёл в звонок.
func ReplyDNS(packet []byte) []byte {
	reply, ok := replyDNS(packet)
	if !ok {
		return nil
	}
	return reply
}

func replyDNS(packet []byte) ([]byte, bool) {
	src, dst, srcPort, dstPort, payload, ok := parseIPv4UDP(packet)
	if !ok || dst != proxyroutes.FakeDNS || dstPort != 53 || len(payload) < 12 {
		return nil, false
	}
	if payload[2]&0x80 != 0 {
		return nil, false
	}
	name, qtype, ok := dnsQuestion(payload)
	if !ok {
		return nil, false
	}
	routes, loaded := proxyroutes.Current()
	if !loaded || !routes.Matches(name) {
		return nil, false
	}
	if qtype != 1 {
		// AAAA, HTTPS и прочие типы нельзя молча бросать в туннель:
		// резолвер телефона ждёт их таймаут и только потом открывает сайт.
		reply := dnsNoAnswer(payload)
		if reply == nil {
			return nil, false
		}
		return buildIPv4UDP(dst, src, dstPort, srcPort, reply), true
	}
	ip, err := assignFake(name)
	if err != nil {
		return nil, false
	}
	dns := dnsAnswer(payload, ip)
	return buildIPv4UDP(dst, src, dstPort, srcPort, dns), true
}

func parseIPv4UDP(packet []byte) (src, dst netip.Addr, srcPort, dstPort int, payload []byte, ok bool) {
	if len(packet) < 28 || packet[0]>>4 != 4 {
		return
	}
	ihl := int(packet[0]&0x0f) * 4
	if ihl < 20 || len(packet) < ihl+8 || packet[9] != 17 {
		return
	}
	src = netip.AddrFrom4([4]byte{packet[12], packet[13], packet[14], packet[15]})
	dst = netip.AddrFrom4([4]byte{packet[16], packet[17], packet[18], packet[19]})
	srcPort = int(binary.BigEndian.Uint16(packet[ihl : ihl+2]))
	dstPort = int(binary.BigEndian.Uint16(packet[ihl+2 : ihl+4]))
	udpLen := int(binary.BigEndian.Uint16(packet[ihl+4 : ihl+6]))
	if udpLen < 8 || ihl+udpLen > len(packet) {
		return
	}
	payload = packet[ihl+8 : ihl+udpLen]
	ok = true
	return
}

func dnsQuestion(msg []byte) (string, uint16, bool) {
	if binary.BigEndian.Uint16(msg[4:6]) != 1 {
		return "", 0, false
	}
	name, off, err := readDNSName(msg, 12)
	if err != nil || off+4 > len(msg) {
		return "", 0, false
	}
	qtype := binary.BigEndian.Uint16(msg[off : off+2])
	return name, qtype, true
}

func readDNSName(msg []byte, off int) (string, int, error) {
	var labels []string
	jumped := false
	end := off
	for hop := 0; hop < 8; hop++ {
		if off >= len(msg) {
			return "", 0, fmt.Errorf("dns name truncated")
		}
		n := int(msg[off])
		if n == 0 {
			if !jumped {
				end = off + 1
			}
			return strings.Join(labels, "."), end, nil
		}
		if n&0xC0 == 0xC0 {
			if off+1 >= len(msg) {
				return "", 0, fmt.Errorf("dns pointer truncated")
			}
			ptr := int(binary.BigEndian.Uint16(msg[off:off+2]) & 0x3FFF)
			if ptr >= len(msg) {
				return "", 0, fmt.Errorf("dns pointer out of range")
			}
			if !jumped {
				end = off + 2
			}
			off = ptr
			jumped = true
			continue
		}
		if n > 63 || off+1+n > len(msg) {
			return "", 0, fmt.Errorf("dns label truncated")
		}
		labels = append(labels, string(msg[off+1:off+1+n]))
		off += 1 + n
	}
	return "", 0, fmt.Errorf("dns name loop")
}

func dnsNoAnswer(query []byte) []byte {
	_, off, err := readDNSName(query, 12)
	if err != nil || off+4 > len(query) {
		return nil
	}
	question := query[12 : off+4]
	resp := make([]byte, 12+len(question))
	copy(resp[:2], query[:2])
	binary.BigEndian.PutUint16(resp[2:4], 0x8180)
	binary.BigEndian.PutUint16(resp[4:6], 1)
	copy(resp[12:], question)
	return resp
}

func dnsAnswer(query []byte, ip netip.Addr) []byte {
	name, off, err := readDNSName(query, 12)
	_ = name
	if err != nil {
		return nil
	}
	question := query[12 : off+4]
	resp := make([]byte, 12+len(question)+16)
	copy(resp[:2], query[:2])
	binary.BigEndian.PutUint16(resp[2:4], 0x8180)
	binary.BigEndian.PutUint16(resp[4:6], 1)
	binary.BigEndian.PutUint16(resp[6:8], 1)
	copy(resp[12:], question)
	answer := resp[12+len(question):]
	binary.BigEndian.PutUint16(answer[0:2], 0xC00C)
	binary.BigEndian.PutUint16(answer[2:4], 1)
	binary.BigEndian.PutUint16(answer[4:6], 1)
	binary.BigEndian.PutUint32(answer[6:10], 60)
	binary.BigEndian.PutUint16(answer[10:12], 4)
	copy(answer[12:16], ip.AsSlice())
	return resp
}

func buildIPv4UDP(src, dst netip.Addr, srcPort, dstPort int, payload []byte) []byte {
	udpLen := 8 + len(payload)
	packet := make([]byte, 20+udpLen)
	packet[0] = 0x45
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
	packet[8] = 64
	packet[9] = 17
	copy(packet[12:16], src.AsSlice())
	copy(packet[16:20], dst.AsSlice())
	binary.BigEndian.PutUint16(packet[10:12], ipChecksum(packet[:20]))
	binary.BigEndian.PutUint16(packet[20:22], uint16(srcPort))
	binary.BigEndian.PutUint16(packet[22:24], uint16(dstPort))
	binary.BigEndian.PutUint16(packet[24:26], uint16(udpLen))
	copy(packet[28:], payload)
	binary.BigEndian.PutUint16(packet[26:28], udpChecksum(src, dst, packet[20:]))
	return packet
}

func ipChecksum(header []byte) uint16 {
	var sum uint32
	for i := 0; i+1 < len(header); i += 2 {
		sum += uint32(binary.BigEndian.Uint16(header[i:]))
	}
	for sum > 0xFFFF {
		sum = (sum >> 16) + (sum & 0xFFFF)
	}
	return ^uint16(sum)
}

func udpChecksum(src, dst netip.Addr, udp []byte) uint16 {
	var sum uint32
	srcRaw := src.As4()
	dstRaw := dst.As4()
	sum += uint32(binary.BigEndian.Uint16(srcRaw[0:2]))
	sum += uint32(binary.BigEndian.Uint16(srcRaw[2:4]))
	sum += uint32(binary.BigEndian.Uint16(dstRaw[0:2]))
	sum += uint32(binary.BigEndian.Uint16(dstRaw[2:4]))
	sum += 17
	sum += uint32(len(udp))
	for i := 0; i+1 < len(udp); i += 2 {
		if i == 6 {
			continue
		}
		sum += uint32(binary.BigEndian.Uint16(udp[i:]))
	}
	if len(udp)%2 == 1 {
		sum += uint32(udp[len(udp)-1]) << 8
	}
	for sum > 0xFFFF {
		sum = (sum >> 16) + (sum & 0xFFFF)
	}
	out := ^uint16(sum)
	if out == 0 {
		return 0xFFFF
	}
	return out
}
