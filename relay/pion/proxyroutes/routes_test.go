package proxyroutes

import (
	"strings"
	"testing"
)

func TestParseSkipsCallAndDirect(t *testing.T) {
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
	if err := Load(text); err != nil {
		t.Fatal(err)
	}
	domains := MatchDomains()
	if strings.Contains(domains, "vk.ru") || strings.Contains(domains, "okcdn.ru") {
		t.Fatalf("call domains leaked into match list: %s", domains)
	}
	if !strings.Contains(domains, "telegram.org") || !strings.Contains(domains, "api.statsig.com") {
		t.Fatalf("proxy names missing: %s", domains)
	}
	if strings.Contains(domains, "instagram") {
		t.Fatalf("bare keyword must not be a DNS suffix: %s", domains)
	}
	cidrs := IPv4CIDRs()
	if !strings.Contains(cidrs, "198.18.0.0/15") || !strings.Contains(cidrs, "91.108.4.0/22") {
		t.Fatalf("cidrs: %s", cidrs)
	}
	if strings.Contains(cidrs, "10.0.0.0/8") || strings.Contains(cidrs, "0.0.0.0/0") {
		t.Fatalf("broad or direct nets leaked: %s", cidrs)
	}
	routes, loaded := Current()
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
