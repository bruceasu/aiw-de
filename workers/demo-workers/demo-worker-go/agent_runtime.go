package main

import (
	"context"
	"errors"
)

// AgentRuntime owns one model execution. Worker lifecycle, leases, workspace
// materialization, evidence, and result publication remain outside this seam.
type AgentRuntime interface {
	Type() string
	Capabilities() AgentRuntimeCapabilities
	Run(context.Context, AgentRunRequest) (AgentRunResult, error)
}

type AgentRuntimeCapabilities struct {
	Resume bool
	AttemptCancellation bool
	EventStreaming bool
	Tools bool
}

type AgentRunRequest struct {
	Task        ClaimedTask
	Workspace   string
	ReadOnly    bool
	Instruction string
	Selection   *NamedAIProfile
	Evidence    *AttemptEvidence
	OnSession   func(string)
}

type AgentRunResult struct {
	SessionID    string
	Output       string
	InputTokens  int64
	OutputTokens int64
	UsageKnown   bool
}

func resolveAgentRuntime(cfg Config) (AgentRuntime, error) {
	if err := validateCodexAuthConfig(cfg); err != nil {
		return nil, err
	}
	switch cfg.AgentRuntime {
	case "codex-app-server":
		return NewCodexAppServerRuntime(cfg), nil
	case "openai-api":
		if cfg.OpenAIAPIKey == "" {
			return nil, errors.New("OPENAI_API_KEY is required for openai-api")
		}
		return NewOpenAIAgentRuntime(cfg), nil
	default:
		return nil, errors.New("unsupported AIW_AGENT_RUNTIME")
	}
}

type managedAgentRuntime interface {
	Start(context.Context) error
	Close(context.Context) error
}

type failureAwareRuntime interface {
	Failure() <-chan struct{}
	FailureError() error
}

