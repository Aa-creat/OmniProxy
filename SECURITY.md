# Security Policy

## Cryptographic & Key Management Standards
- **Local Secrets**: Proxy credentials and Wi-Fi Direct passphrases are encrypted at rest with **AES-256-GCM** via **Android Keystore** (hardware-backed StrongBox on API 28+ when available, TEE otherwise) with per-field AAD binding and randomized 96-bit IVs.
- **APK Signing**: Release builds use APK Signature Scheme **v2/v3** (`v1` legacy JAR signing disabled for `minSdk 26+`) via `apksigner`, with keystore credentials passed exclusively through environment variables (`env:`).
- **SSRF & Network Isolation**: Outbound proxy connections block loopback, link-local/metadata (`169.254.0.0/16`), unspecified, multicast, and private RFC1918/ULA ranges post-DNS resolution.

## Reporting a Vulnerability
Please report security issues privately via GitHub Security Advisories (`Security` -> `Advisories` -> `Report a vulnerability`).
