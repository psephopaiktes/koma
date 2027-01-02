# Feature review

All three reviewers read the feature range, their roles and both context files. Design and structure applied the feature standard. The style review used its own rubric.

## Design
- D11-01 Blocker, lines 12–14. Compare the old finish, a direct scan and a full enlarger simulation.
- D11-02 Major, lines 7–12. Distinguish JPEG from RAW and specify stage order, extended RGB, exposure and grain.
- D11-03 Major, line 9. Fix seed identity and crop rounding. Distinguish preview averaging from exact crop alignment.
- D11-04 Major, lines 14–17. Specify color, grain, routing and resource gates.

## Structure
- S11-01 Blocker, lines 11–14. State reasons for rejecting the alternatives.
- S11-02 Major, lines 11–17. Limit work for large frames and explain failure handling.
- S11-03 Major, lines 6–12. Give a processing order.

## Style
- T1 Major, line 4. The old saturation target is limited by gamut and only one noise component is shared within a 2×2 cell.
- T2 Major, line 7. Grain still needs a stable seed and geometry.
- T3 Nit, line 7. Specify what RAW retains.
- T4 Major, lines 9 and 17. Replace subjective acceptance criteria with measurements.
- T5 Major, line 14. Separate comparison to alpha 10 from an unsupported claim of photographic accuracy.
