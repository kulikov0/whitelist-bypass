package proxyroutes

import (
	"encoding/binary"
	"fmt"
	"net/netip"
	"sort"
	"strings"
	"sync"
)

// Подставные адреса только для имён из правил прокси.
// 198.18.0.2 занят DNS-резолвером туннеля и наружу не отдаётся.
var (
	FakeNet  = netip.MustParsePrefix("198.18.0.0/15")
	FakeDNS  = netip.MustParseAddr("198.18.0.2")
	fakeNext = netip.MustParseAddr("198.18.0.3")
	fakeLast = netip.MustParseAddr("198.19.255.254")
)

var callDirectSuffixes = []string{
	"vk.ru",
	"vk.com",
	"vk.me",
	"userapi.com",
	"okcdn.ru",
	"vkuser.net",
	"vkuservideo.net",
	"vkuseraudio.net",
	"vk-cdn.net",
	"mycdn.me",
}

type Routes struct {
	Suffixes []string
	Exact    map[string]struct{}
	Keywords []string
	CIDRs    []netip.Prefix
}

var state struct {
	sync.Mutex
	routes   Routes
	hostToIP map[string]netip.Addr
	ipToHost map[netip.Addr]string
	nextIP   netip.Addr
	loaded   bool
}

func CallDirect(host string) bool {
	name := NormalizeHost(host)
	if name == "" {
		return false
	}
	for _, suffix := range callDirectSuffixes {
		if name == suffix || strings.HasSuffix(name, "."+suffix) {
			return true
		}
	}
	return false
}

func NormalizeHost(host string) string {
	return strings.Trim(strings.ToLower(strings.TrimSpace(host)), ".")
}

func (r Routes) Matches(host string) bool {
	name := NormalizeHost(host)
	if name == "" || CallDirect(name) {
		return false
	}
	if _, ok := r.Exact[name]; ok {
		return true
	}
	for _, suffix := range r.Suffixes {
		if name == suffix || strings.HasSuffix(name, "."+suffix) {
			return true
		}
	}
	for _, keyword := range r.Keywords {
		if len(keyword) >= 4 && strings.Contains(name, keyword) {
			return true
		}
	}
	return false
}

func Parse(text string) (Routes, error) {
	routes := Routes{Exact: map[string]struct{}{}}
	seenDomain := map[string]struct{}{}
	seenCIDR := map[string]struct{}{}
	for _, line := range strings.Split(text, "\n") {
		raw := strings.TrimSpace(line)
		if raw == "" || strings.HasPrefix(raw, "#") {
			continue
		}
		parts := strings.Split(raw, ",")
		if len(parts) < 2 {
			continue
		}
		kind := strings.TrimSpace(parts[0])
		value := strings.TrimSpace(parts[1])
		if len(parts) >= 3 && strings.TrimSpace(parts[2]) != "PROXY" {
			continue
		}
		switch kind {
		case "DOMAIN-SUFFIX", "DOMAIN", "DOMAIN-KEYWORD":
			host := NormalizeHost(value)
			if host == "" || CallDirect(host) || strings.ContainsAny(host, " /:@") {
				continue
			}
			if _, ok := seenDomain[kind+" "+host]; ok {
				continue
			}
			seenDomain[kind+" "+host] = struct{}{}
			switch kind {
			case "DOMAIN-SUFFIX":
				routes.Suffixes = append(routes.Suffixes, host)
			case "DOMAIN":
				routes.Exact[host] = struct{}{}
			default:
				routes.Keywords = append(routes.Keywords, host)
			}
		case "IP-CIDR":
			prefix, err := netip.ParsePrefix(value)
			if err != nil || !prefix.Addr().Is4() || prefix.Bits() < 8 {
				continue
			}
			prefix = prefix.Masked()
			key := prefix.String()
			if _, ok := seenCIDR[key]; ok {
				continue
			}
			seenCIDR[key] = struct{}{}
			routes.CIDRs = append(routes.CIDRs, prefix)
		}
	}
	if len(routes.Suffixes) == 0 && len(routes.Exact) == 0 && len(routes.Keywords) == 0 && len(routes.CIDRs) == 0 {
		return Routes{}, fmt.Errorf("proxy routes: no rules")
	}
	return routes, nil
}

func resetFakeLocked() {
	state.hostToIP = map[string]netip.Addr{}
	state.ipToHost = map[netip.Addr]string{}
	state.nextIP = fakeNext
}

// Load принимает файл правил. Строки не из прокси, домены звонка и слишком широкие сети отбрасываются.
func Load(text string) error {
	routes, err := Parse(text)
	if err != nil {
		return err
	}
	state.Lock()
	defer state.Unlock()
	state.routes = routes
	state.loaded = true
	resetFakeLocked()
	return nil
}

// MatchDomains — имена, чьи DNS-запросы надо забирать в туннель.
func MatchDomains() string {
	state.Lock()
	defer state.Unlock()
	domains := make([]string, 0, len(state.routes.Suffixes)+len(state.routes.Exact))
	domains = append(domains, state.routes.Suffixes...)
	for host := range state.routes.Exact {
		domains = append(domains, host)
	}
	for _, keyword := range state.routes.Keywords {
		if strings.Contains(keyword, ".") {
			domains = append(domains, keyword)
		}
	}
	sort.Strings(domains)
	return strings.Join(domains, "\n")
}

// IPv4CIDRs — сети, которые туннель забирает: подставной диапазон и IP из правил.
func IPv4CIDRs() string {
	state.Lock()
	defer state.Unlock()
	lines := []string{FakeNet.String()}
	cidrs := append([]netip.Prefix(nil), state.routes.CIDRs...)
	sort.Slice(cidrs, func(i, j int) bool { return cidrs[i].String() < cidrs[j].String() })
	for _, prefix := range cidrs {
		lines = append(lines, prefix.String())
	}
	return strings.Join(lines, "\n")
}

// DNSAddress — адрес, на который клиент шлёт DNS только для имён из правил.
func DNSAddress() string {
	return FakeDNS.String()
}

func Current() (Routes, bool) {
	state.Lock()
	defer state.Unlock()
	return state.routes, state.loaded
}

func LookupFake(ip netip.Addr) (string, bool) {
	state.Lock()
	defer state.Unlock()
	host, ok := state.ipToHost[ip]
	return host, ok
}

func AssignFake(host string) (netip.Addr, error) {
	name := NormalizeHost(host)
	state.Lock()
	defer state.Unlock()
	if ip, ok := state.hostToIP[name]; ok {
		return ip, nil
	}
	if !state.nextIP.IsValid() || state.nextIP.Compare(fakeLast) > 0 {
		return netip.Addr{}, fmt.Errorf("fake-ip pool exhausted")
	}
	ip := state.nextIP
	state.nextIP = stepIP(ip)
	state.hostToIP[name] = ip
	state.ipToHost[ip] = name
	return ip, nil
}

func stepIP(ip netip.Addr) netip.Addr {
	raw := ip.As4()
	n := binary.BigEndian.Uint32(raw[:]) + 1
	var out [4]byte
	binary.BigEndian.PutUint32(out[:], n)
	return netip.AddrFrom4(out)
}
