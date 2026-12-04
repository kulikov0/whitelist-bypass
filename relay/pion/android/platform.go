package android

import (
	"bufio"
	"fmt"
	"os"
	"strings"
	"sync"

	"github.com/kulikov0/headless-client/webrtc"
	"whitelist-bypass/relay/common"
)

var stdinReader = bufio.NewReader(os.Stdin)
var stdinMu sync.Mutex
var resolveMu sync.Mutex

func ReadStdinLine() (string, error) {
	stdinMu.Lock()
	defer stdinMu.Unlock()
	line, err := stdinReader.ReadString('\n')
	if err != nil {
		return "", err
	}
	return strings.TrimSpace(line), nil
}

func RequestResolve(hostname string) (string, error) {
	resolveMu.Lock()
	defer resolveMu.Unlock()
	stdinMu.Lock()
	fmt.Printf("RESOLVE:%s\n", hostname)
	stdinMu.Unlock()
	line, err := ReadStdinLine()
	if err != nil {
		return "", fmt.Errorf("read resolve response: %w", err)
	}
	if line == "" {
		return "", fmt.Errorf("empty resolve for %s", hostname)
	}
	return line, nil
}

type StatusEmitter struct{}

func (StatusEmitter) EmitStatus(status string)   { common.EmitStatus(status) }
func (StatusEmitter) EmitStatusError(msg string) { common.EmitStatusError(msg) }

type PCConfigurer struct {
	MaxReadBuffer bool
}

func (c PCConfigurer) ConfigureSettingEngine(settingEngine *webrtc.SettingEngine) {
	settingEngine.SetNet(&common.AndroidNet{MaxReadBuffer: c.MaxReadBuffer})
}
