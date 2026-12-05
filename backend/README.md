# PeerForge Backend (Control Plane)

This directory is reserved for the Java + Spring Boot modular monolith control plane as specified in `sys.md` (Section 10).

Planned modules:
- `auth`
- `users`
- `repositories`
- `identity`
- `permissions`
- `peers`
- `git`
- `collaboration` (`issues`, `patches`, `reviews`)
- `events`
- `common`

Testing stack (when implemented): JUnit 5, Mockito, Spring Boot Test, MockMvc, and Testcontainers (PostgreSQL).
