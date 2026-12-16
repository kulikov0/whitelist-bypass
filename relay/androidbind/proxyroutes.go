package androidbind

import "whitelist-bypass/relay/pion/proxyroutes"

// LoadProxyRoutes принимает текст proxy-routes.txt (как у iOS).
func LoadProxyRoutes(text string) error {
	return proxyroutes.Load(text)
}

// ProxyMatchDomains — домены для DNS match в split-туннеле.
func ProxyMatchDomains() string {
	return proxyroutes.MatchDomains()
}

// ProxyIPv4CIDRs — CIDR для include routes (fake-ip пул + IP-CIDR из правил).
func ProxyIPv4CIDRs() string {
	return proxyroutes.IPv4CIDRs()
}

// ProxyDNSAddress — адрес локального DNS в туннеле.
func ProxyDNSAddress() string {
	return proxyroutes.DNSAddress()
}
