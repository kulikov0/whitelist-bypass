package ios

import (
	"encoding/binary"
	"net/netip"
	"strings"
	"testing"

	"whitelist-bypass/relay/pion/proxyroutes"
)

func TestParseProxyRoutesSkipsCallAndDirect(t *testing.T) {
	text := `
# comment
DOMAIN-SUFFIX,telegram.org,PROXY
DOMAIN-SUFFIX,vk.ru,PROXY
DOMAIN-SUFFIX,okcdn.ru
DOMAIN,api.statsig.com,PROXY
DOMAIN-KEYWORD,instagram,PROXY
IP-CIDR,91.108.4.0/22,PROXY,no-resolve
IP-CIDR,10.0.0.0/8,DIRECT
IP-CIDR,0.0.0.0/0,PROXY
PROCESS-NAME,Telegram,PROXY
socks://user:pass@127.0.0.1:1081
FINAL,DIRECT
`
	if err := LoadProxyRoutes(text); err != nil {
		t.Fatal(err)
	}
	domains := ProxyMatchDomains()
	if strings.Contains(domains, "vk.ru") || strings.Contains(domains, "okcdn.ru") {
		t.Fatalf("call domains leaked into match list: %s", domains)
	}
	if !strings.Contains(domains, "telegram.org") || !strings.Contains(domains, "api.statsig.com") {
		t.Fatalf("proxy names missing: %s", domains)
	}
	if strings.Contains(domains, "instagram") {
		t.Fatalf("bare keyword must not be a DNS suffix: %s", domains)
	}
	cidrs := ProxyIPv4CIDRs()
	if !strings.Contains(cidrs, "198.18.0.0/15") || !strings.Contains(cidrs, "91.108.4.0/22") {
		t.Fatalf("cidrs: %s", cidrs)
	}
	if strings.Contains(cidrs, "10.0.0.0/8") || strings.Contains(cidrs, "0.0.0.0/0") {
		t.Fatalf("broad or direct nets leaked: %s", cidrs)
	}
	routes, loaded := proxyroutes.Current()
	if !loaded {
		t.Fatal("expected loaded")
	}
	if !routes.Matches("a.telegram.org") || !routes.Matches("cdninstagram.com") {
		t.Fatal("expected proxy names to match")
	}
	if routes.Matches("vk.ru") || routes.Matches("calls.okcdn.ru") || routes.Matches("ya.ru") {
		t.Fatal("whitelist name matched proxy rules")
	}
}

func TestReplyDNSReturnsFakeIPAndRemembersHost(t *testing.T) {
	if err := LoadProxyRoutes("DOMAIN-SUFFIX,telegram.org\nIP-CIDR,91.108.4.0/22\n"); err != nil {
		t.Fatal(err)
	}
	packet := dnsQueryPacket("telegram.org", netip.MustParseAddr("10.0.0.2"), 53000)
	reply := ReplyDNS(packet)
	if len(reply) == 0 {
		t.Fatal("expected a DNS reply")
	}
	header := append([]byte(nil), reply[:20]...)
	gotIPSum := binary.BigEndian.Uint16(header[10:12])
	binary.BigEndian.PutUint16(header[10:12], 0)
	if ipChecksum(header) != gotIPSum {
		t.Fatal("ipv4 checksum mismatch")
	}
	udp := reply[20:]
	gotUDPSum := binary.BigEndian.Uint16(udp[6:8])
	src, dst, _, _, _, ok := parseIPv4UDP(reply)
	if !ok {
		t.Fatal("reply is not udp")
	}
	if udpChecksum(src, dst, udp) != gotUDPSum {
		t.Fatal("udp checksum mismatch")
	}
	_, dst, _, dstPort, payload, ok := parseIPv4UDP(reply)
	if !ok || dst != netip.MustParseAddr("10.0.0.2") || dstPort != 53000 {
		t.Fatalf("reply was not sent back to the client")
	}
	if len(payload) < 16 {
		t.Fatal("short dns payload")
	}
	ip := netip.AddrFrom4([4]byte(payload[len(payload)-4:]))
	if !proxyroutes.FakeNet.Contains(ip) || ip == proxyroutes.FakeDNS {
		t.Fatalf("bad fake ip %s", ip)
	}
	host, found := lookupFake(ip)
	if !found || host != "telegram.org" {
		t.Fatalf("lookup = %q %v", host, found)
	}
	again := ReplyDNS(packet)
	_, _, _, _, payload2, ok := parseIPv4UDP(again)
	if !ok {
		t.Fatal("second reply missing")
	}
	ip2 := netip.AddrFrom4([4]byte(payload2[len(payload2)-4:]))
	if ip2 != ip {
		t.Fatalf("fake ip changed: %s %s", ip, ip2)
	}
	if ReplyDNS(dnsQueryPacket("vk.ru", netip.MustParseAddr("10.0.0.2"), 53001)) != nil {
		t.Fatal("vk.ru must not get a fake ip")
	}
	if ReplyDNS([]byte{0x45, 0x00}) != nil {
		t.Fatal("truncated packet must be ignored")
	}
}

func dnsQueryPacket(name string, src netip.Addr, srcPort int) []byte {
	return dnsQuery(name, src, srcPort, 1)
}

func TestReplyDNSHTTPSIsEmpty(t *testing.T) {
	if err := LoadProxyRoutes("DOMAIN-SUFFIX,telegram.org\n"); err != nil {
		t.Fatal(err)
	}
	reply := ReplyDNS(dnsQuery("telegram.org", netip.MustParseAddr("10.0.0.2"), 53003, 65))
	if len(reply) == 0 {
		t.Fatal("expected an empty HTTPS reply")
	}
	_, _, _, _, payload, ok := parseIPv4UDP(reply)
	if !ok || binary.BigEndian.Uint16(payload[6:8]) != 0 {
		t.Fatal("HTTPS reply must not invent an address")
	}
}

func TestReplyDNSAAAAIsEmpty(t *testing.T) {
	if err := LoadProxyRoutes("DOMAIN-SUFFIX,telegram.org\n"); err != nil {
		t.Fatal(err)
	}
	reply := ReplyDNS(dnsQuery("telegram.org", netip.MustParseAddr("10.0.0.2"), 53002, 28))
	if len(reply) == 0 {
		t.Fatal("expected an empty AAAA reply")
	}
	_, _, _, _, payload, ok := parseIPv4UDP(reply)
	if !ok || binary.BigEndian.Uint16(payload[6:8]) != 0 {
		t.Fatal("AAAA reply must not invent an address")
	}
}

func dnsQuery(name string, src netip.Addr, srcPort int, qtype uint16) []byte {
	var labels []byte
	for _, label := range strings.Split(name, ".") {
		labels = append(labels, byte(len(label)))
		labels = append(labels, label...)
	}
	labels = append(labels, 0)
	dns := make([]byte, 12+len(labels)+4)
	binary.BigEndian.PutUint16(dns[0:2], 0x1234)
	binary.BigEndian.PutUint16(dns[2:4], 0x0100)
	binary.BigEndian.PutUint16(dns[4:6], 1)
	copy(dns[12:], labels)
	off := 12 + len(labels)
	binary.BigEndian.PutUint16(dns[off:off+2], qtype)
	binary.BigEndian.PutUint16(dns[off+2:off+4], 1)
	return buildIPv4UDP(src, proxyroutes.FakeDNS, srcPort, 53, dns)
}
