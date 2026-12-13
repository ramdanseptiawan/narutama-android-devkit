package auth

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"math/big"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
)

type PairingManager struct {
	mu              sync.Mutex
	certFingerprint string
	oneTimeSecret   string
	secretExpiresAt time.Time
	secretConsumed  bool
	failedAttempts  int
	activeTokens    map[string]string // token -> clientId
}

func NewSelfSignedLoopbackTLS() (tls.Certificate, string, error) {
	priv, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return tls.Certificate{}, "", err
	}
	serialLimit := new(big.Int).Lsh(big.NewInt(1), 128)
	serial, err := rand.Int(rand.Reader, serialLimit)
	if err != nil {
		return tls.Certificate{}, "", err
	}
	tmpl := x509.Certificate{
		SerialNumber: serial,
		Subject:      pkix.Name{CommonName: "narutama-devkitd-loopback"},
		NotBefore:    time.Now().Add(-1 * time.Minute),
		NotAfter:     time.Now().Add(365 * 24 * time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature | x509.KeyUsageKeyEncipherment,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		IPAddresses:  []net.IP{net.ParseIP("127.0.0.1")},
	}
	derBytes, err := x509.CreateCertificate(rand.Reader, &tmpl, &tmpl, &priv.PublicKey, priv)
	if err != nil {
		return tls.Certificate{}, "", err
	}
	sum := sha256.Sum256(derBytes)
	fpHex := hex.EncodeToString(sum[:])

	cert := tls.Certificate{
		Certificate: [][]byte{derBytes},
		PrivateKey:  priv,
	}
	return cert, fpHex, nil
}

func RandomHex(numBytes int) (string, error) {
	buf := make([]byte, numBytes)
	if _, err := rand.Read(buf); err != nil {
		return "", err
	}
	return hex.EncodeToString(buf), nil
}

func NewPairingManager(certFingerprint string) (*PairingManager, string, error) {
	secret, err := RandomHex(24)
	if err != nil {
		return nil, "", err
	}
	pm := &PairingManager{
		certFingerprint: certFingerprint,
		oneTimeSecret:   secret,
		secretExpiresAt: time.Now().Add(5 * time.Minute),
		activeTokens:    make(map[string]string),
	}
	return pm, secret, nil
}

func (pm *PairingManager) Enroll(submittedSecret, expectedFp string) (clientId string, token string, ok bool) {
	pm.mu.Lock()
	defer pm.mu.Unlock()

	if pm.failedAttempts >= 5 || pm.secretConsumed || time.Now().After(pm.secretExpiresAt) {
		return "", "", false
	}
	if !strings.EqualFold(strings.TrimSpace(expectedFp), pm.certFingerprint) {
		pm.failedAttempts++
		return "", "", false
	}
	if subtle.ConstantTimeCompare([]byte(submittedSecret), []byte(pm.oneTimeSecret)) != 1 {
		pm.failedAttempts++
		return "", "", false
	}
	pm.secretConsumed = true
	cid, _ := RandomHex(8)
	tok, _ := RandomHex(32) // 256-bit random session token
	pm.activeTokens[tok] = "client-" + cid
	return "client-" + cid, tok, true
}

func (pm *PairingManager) RevokeAll() {
	pm.mu.Lock()
	defer pm.mu.Unlock()
	pm.activeTokens = make(map[string]string)
}

func (pm *PairingManager) RequireBearer(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		// Reject browser cross-origin hijacking attempts (architecture.md §7.1)
		if r.Header.Get("Origin") != "" {
			http.Error(w, `{"code":"FORBIDDEN_ORIGIN","message":"Browser Origin rejected","recoverable":false}`, http.StatusForbidden)
			return
		}
		hdr := r.Header.Get("Authorization")
		if !strings.HasPrefix(hdr, "Bearer ") {
			http.Error(w, `{"code":"UNAUTHORIZED","message":"Missing Bearer token","recoverable":true}`, http.StatusUnauthorized)
			return
		}
		tok := strings.TrimPrefix(hdr, "Bearer ")
		pm.mu.Lock()
		_, valid := pm.activeTokens[tok]
		pm.mu.Unlock()
		if !valid {
			http.Error(w, `{"code":"UNAUTHORIZED","message":"Invalid or revoked pairing token","recoverable":true}`, http.StatusUnauthorized)
			return
		}
		next(w, r)
	}
}
