# Alpha 11 review decisions

Five stages with ten fresh assignments. The reports summarize the first pass. The implementation plan below and in design.md includes the resulting corrections. It has not received a second independent approval.

| Priority | Findings | Action |
|---|---|---|
|Blocker|D11-01 S11-01|Choose a single scan for color. Reject a second paper exposure and retaining only a global chroma multiplier.|
|Blocker|R11-01 B11-01|List implementation and test paths. Check modules independently, then gate release on Android and upgrade tests.|
|Major|Z1 Z2 I1 C3 T1 D11-02 S11-03 R11-03 B11-02 TS4 TS5|Mix optical densities before transmission, sum light in linear space. Remove redundant matrix. Restore luminance after interpolation. Reuse the soft gamut limit.|
|Major|C1 D11-04 S11-02 T4 T5 R11-02 B11-03 R11-05 B11-05 TS1 TS2|Pin the bulletin, input data, transfer function and acceptance grid. Distinguish regression tests from evidence of a lab match.|
|Major|C4 T2 D11-03 R11-04 B11-04 TS3|Seed from original bytes. Bound noise in the linear domain. Compare crops, scale and neighboring samples.|
|Major|C2 T3 R11-06|Define original retention, both settings entry points, privacy disclosures and version fallback.|
|Nit|Z3 Z8-1 Z8-2 C5|Use a single reference in code for sampled values. Reuse the coordinate hash. Link pinned source notes.|

See [design decisions](design.md) and [sources and validation](../../snap-negative.md). Field checks remain necessary for the actual optics, phone performance and subjective color.
