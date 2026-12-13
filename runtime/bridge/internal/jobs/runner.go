package jobs

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sync"
	"time"
)

var (
	ErrBusyBuildLock = errors.New("another managed build is currently active (global cap = 1)")
	modulePattern    = regexp.MustCompile(`^:[a-zA-Z0-9_-]+(:[a-zA-Z0-9_-]+)*$`)
)

type BuildRunner struct {
	mu          sync.Mutex
	activeJobID string
	activeCancel context.CancelFunc
	NarutamaHome string
}

func NewBuildRunner(narutamaHome string) *BuildRunner {
	return &BuildRunner{NarutamaHome: narutamaHome}
}

func AllowedGradleTask(enumName string) (string, error) {
	switch enumName {
	case "ASSEMBLE_DEBUG":
		return "assembleDebug", nil
	case "CLEAN":
		return "clean", nil
	case "TEST_DEBUG_UNIT_TEST":
		return "testDebugUnitTest", nil
	case "BUNDLE_RELEASE":
		return "bundleRelease", nil
	default:
		return "", fmt.Errorf("disallowed managed task: %s", enumName)
	}
}

// SpawnManagedGradle invokes ./gradlew with a fixed argv array and explicit working directory —
// zero shell interpolation (architecture.md §9.3, §15).
func (b *BuildRunner) SpawnManagedGradle(
	jobID, projectDir, moduleName, taskEnum, aapt2Path string,
	maxHeapMiB, workers int,
	offline bool,
	onLog func(stream, line string),
) (int, error) {
	if !modulePattern.MatchString(moduleName) {
		return -1, fmt.Errorf("invalid module selector: %s", moduleName)
	}
	gradleTask, err := AllowedGradleTask(taskEnum)
	if err != nil {
		return -1, err
	}

	b.mu.Lock()
	if b.activeJobID != "" {
		busy := b.activeJobID
		b.mu.Unlock()
		return -1, fmt.Errorf("%w: %s", ErrBusyBuildLock, busy)
	}
	ctx, cancel := context.WithCancel(context.Background())
	b.activeJobID = jobID
	b.activeCancel = cancel
	b.mu.Unlock()

	defer func() {
		b.mu.Lock()
		b.activeJobID = ""
		b.activeCancel = nil
		b.mu.Unlock()
	}()

	argv := []string{
		fmt.Sprintf("%s:%s", moduleName, gradleTask),
		"--no-daemon",
		"--console=plain",
		fmt.Sprintf("--max-workers=%d", workers),
	}
	if offline {
		argv = append(argv, "--offline")
	}
	if aapt2Path != "" {
		argv = append(argv, fmt.Sprintf("-Pandroid.aapt2FromMavenOverride=%s", aapt2Path))
	}

	wrapper := filepath.Join(projectDir, "gradlew")
	cmd := exec.CommandContext(ctx, wrapper, argv...)
	cmd.Dir = projectDir
	cmd.Env = append(os.Environ(),
		fmt.Sprintf("GRADLE_USER_HOME=%s", filepath.Join(b.NarutamaHome, "cache", "gradle")),
		fmt.Sprintf("ORG_GRADLE_JVMARGS=-Xmx%dm -Dfile.encoding=UTF-8", maxHeapMiB),
	)

	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return -1, err
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		return -1, err
	}
	if err := cmd.Start(); err != nil {
		return -1, err
	}

	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		sc := bufio.NewScanner(stdout)
		for sc.Scan() {
			onLog("stdout", sc.Text())
		}
	}()
	go func() {
		defer wg.Done()
		sc := bufio.NewScanner(stderr)
		for sc.Scan() {
			onLog("stderr", sc.Text())
		}
	}()
	wg.Wait()

	waitErr := cmd.Wait()
	if waitErr == nil {
		return 0, nil
	}
	var exitErr *exec.ExitError
	if errors.As(waitErr, &exitErr) {
		return exitErr.ExitCode(), nil
	}
	return 1, waitErr
}

func (b *BuildRunner) CancelActive() bool {
	b.mu.Lock()
	cancel := b.activeCancel
	b.mu.Unlock()
	if cancel != nil {
		cancel()
		time.Sleep(50 * time.Millisecond)
		return true
	}
	return false
}
