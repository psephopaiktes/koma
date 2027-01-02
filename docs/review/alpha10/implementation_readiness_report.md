# Readiness review · plan lines 28–35 before final decisions
The design was not ready on first review. All three fresh reviewers read their roles, plan range and baseline. Readiness and codebase reviewers also read the readiness standard and checked the source. The design appendix and consolidated decisions answer the following findings.

- IR1, CB3 Blocker and ST9-01, ST9-02 Major. Specify exact fit samples, curve, coefficients, transfer and limits, including replacement of 1.025. Define held-out test before fitting.
- IR2, CB4 Blocker and ST9-03 Major. Define how the paper floor blends with existing tint, the toe, donor threshold, border and exposure order. Separate invariant floor from changing pixel values.
- IR3, CB1 Blocker. Hash full original JPEG before sanitization, including any trailer. Result bytes cannot equal the original after EXIF removal.
- CB2 Blocker. Check allowed canonical original under lock, phase, retention, file contents and pending rollback before manifest.
- IR4, CB5, CB6 Major. Define tap-time selection, life of picker, absent files, JSON and settings precedence. Preserve legacy unknowns. Exercise stale and partial export.
- IR5, CB7 Major. Specify existing and new paths, source sets, build commands, independent rollback and upgrade evidence.
- ST9-04 Nit. SaveRecord is the source type.
