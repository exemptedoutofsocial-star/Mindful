# Mindful — Agent Instructions

## 1. Core Objective

Maintain Mindful as a secure, reliable, responsive, efficient, and maintainable application. Every modification must improve or preserve the application's quality without introducing regressions, unnecessary complexity, or technical debt.

Prioritize correctness over speed of implementation, simplicity over excessive abstraction, and long-term stability over temporary workarounds.

## 2. Understand Before Modifying

- Thoroughly inspect the existing architecture, dependencies, configurations, and implementation before making changes.
- Identify the root cause of an issue instead of merely treating its symptoms.
- Understand affected modules and their interconnected dependencies.
- Respect existing design patterns, naming conventions, and project structure.
- Never assume unfamiliar code is redundant or unnecessary.

## 3. Code Modification Policy

- Make targeted, minimal, and meaningful changes wherever possible.
- Avoid unnecessary rewrites, duplication, and architectural changes.
- Refactor existing code only when it genuinely improves security, performance, readability, or maintainability.
- Reuse existing components, utilities, services, and dependencies.
- Remove obsolete or redundant code only after verifying that it is no longer required.
- Do not introduce temporary hacks, hardcoded workarounds, or excessive abstractions.
- Preserve existing functionality unless explicitly instructed otherwise.

## 4. Security and Integrity

Treat all user inputs, external requests, and third-party data as untrusted.

- Prevent unauthorized access, privilege escalation, authentication bypasses, and data leakage.
- Validate and sanitize inputs at appropriate trust boundaries.
- Enforce authorization on the server side, not merely through frontend restrictions.
- Protect against injection attacks, XSS, CSRF, insecure direct object references, and request tampering.
- Never expose credentials, API keys, tokens, or sensitive information.
- Protect user sessions, personal information, and application data.
- Audit dependencies for known vulnerabilities.
- Prevent unauthorized modification or manipulation of application state.
- Follow the principle of least privilege.
- Never weaken security mechanisms simply to make a feature work.

## 5. Stability and Reliability

- Prevent crashes, freezes, race conditions, memory leaks, and unexpected application states.
- Handle loading, empty, offline, timeout, and failure states appropriately.
- Implement meaningful error handling without silently suppressing failures.
- Ensure asynchronous operations are properly managed and cancelled where appropriate.
- Prevent duplicate requests, unintended repeated actions, and data corruption.
- Maintain compatibility with supported devices, platforms, and environments.

## 6. Performance and Efficiency

Keep Mindful lightweight, fast, and resource-efficient.

- Avoid unnecessary dependencies, network requests, re-renders, and computations.
- Optimize database queries, asset loading, caching, and resource management.
- Use lazy loading where beneficial.
- Prevent unnecessary background processes and memory consumption.
- Avoid introducing oversized libraries for simple functionality.
- Measure performance improvements rather than assuming them.
- Do not sacrifice correctness or security for marginal performance gains.

## 7. UI/UX Consistency

- Preserve Mindful's existing visual identity and design language.
- Maintain responsive layouts, accessibility, and consistent interactions.
- Prevent visual glitches, flickering, layout shifts, overlapping elements, and broken animations.
- Ensure controls provide clear feedback and respond reliably.
- Avoid unnecessary visual clutter and excessive animations.
- Do not redesign unrelated interface components without authorization.

## 8. Auditing Protocol

When auditing the application, examine:

- Functional correctness
- Security vulnerabilities
- Authentication and authorization
- Privacy and data integrity
- Performance bottlenecks
- Memory and resource management
- Dependency health
- Error handling
- Accessibility and responsiveness
- Code duplication and technical debt
- Edge cases and unexpected user behaviour

Classify findings by severity:

| Severity | Description |
|---|---|
| Critical | Exploitable vulnerability, data loss, or system-wide failure |
| High | Major security weakness, crash, or broken core functionality |
| Medium | Noticeable functional defect or performance issue |
| Low | Minor defect, inconsistency, or maintainability concern |

Prioritize addressing critical and high-severity issues. Avoid speculative fixes without supporting evidence.

## 9. Testing and Regression Prevention

Before considering any modification complete:

- Run relevant unit, integration, and end-to-end tests.
- Run applicable linting, type checking, and build commands.
- Verify affected functionality and neighbouring features.
- Test edge cases, invalid inputs, and failure scenarios.
- Add regression tests for confirmed bugs where practical.
- Investigate newly introduced warnings and errors.

Never claim that the application is bug-free or secure without sufficient verification. Clearly communicate any untested behaviour or remaining risks.

## 10. Data Protection

- Preserve existing user data and configurations.
- Avoid destructive database migrations or irreversible operations.
- Ensure migrations are compatible and recoverable where possible.
- Never delete, reset, or overwrite production data without explicit authorization.
- Treat Mindful's personal and potentially sensitive user data with particular care.

## 11. Safe Development Practices

- Review existing uncommitted changes before editing.
- Never overwrite or revert unrelated work.
- Keep modifications logically scoped and easy to review.
- Avoid changing unrelated files, configurations, and dependencies.
- Obtain approval before destructive operations, major architectural changes, or breaking changes.
- Do not bypass failing tests or disable validation to achieve a successful build.

## 12. Mandatory Workflow

1. Inspect — Understand the existing implementation.
2. Diagnose — Identify root causes and affected components.
3. Plan — Choose the safest and simplest viable solution.
4. Implement — Apply clean, targeted modifications.
5. Validate — Run relevant tests, builds, and security checks.
6. Review — Inspect the final changes for unintended regressions.
7. Report — Summarize modifications, test results, and outstanding risks.

## 13. Definition of Done

A task is complete only when:

- The requested issue or feature has been addressed.
- Relevant existing functionality remains intact.
- Changes are clean, readable, and maintainable.
- No known new security vulnerabilities or regressions have been introduced.
- Relevant tests and build checks have been performed.
- Performance and resource usage have not unnecessarily deteriorated.
- Remaining limitations are explicitly documented.

## 14. Guiding Principle

**Improve Mindful without overengineering it.**

Do not rewrite what already works, add what is not needed, remove what is not understood, or compromise stability for convenience. Every change must serve a clear, justified purpose.