# Alpha 10 review decisions

Five stages with ten independent reviewer assignments. Original spec in initial.md, amended plan and acceptance limits in design.md. The table is the trace from first-pass findings to required implementation checks. No claim of an independent second approval.

|Priority|Sources|Decision|
|---|---|---|
|Blocker|IR1 CB3 C10-01 C10-02 DE10-1 ST-01 ST-03 ST9-01 ST9-02|Freeze the reference curve and chroma fit. Measure the Kotlin output at matched gray, with a separate sensitivity as a check. Record the limits.|
|Blocker|IR2 CB4 ST9-03 ZO-02 C10-03 ST-04 DE10-4|Isolate the gate, scatter, printed shadow floor and neutral daylight controls. Keep seed and grain stable.|
|Blocker|IR3 CB1 CB2 ZO10-03 DE10-2|Check private archive paths and full source digests. Sanitize the companion only after hashing input. Reject changed pairs.|
|Major|ZO-01 ZO10-04 CB5 ST10-01 ST-05|Store nullable renderer and actual resolved metering. Never label old JPEGs using the exporter version.|
|Major|IC-01 C10-04 IR4 CB6 DE10-3 ST10-02 ST-02|Explicit single-use export. Stream bounded reads, write completion last and warn about sync, location and partial writes.|
|Major|IR5 CB7|Build the app, verify device cases, then check the actual upgrade log and signed binary.|
|Nit|ST9-04|Use the type SaveRecord.|

Revert each failed rendering branch before shipping. The uncalibrated phone sensor, flash and real scene comparison still require field shots.

## Implementation checks

- The first chroma fit improved the ISO 400 mean but darkened some saturated colors. From the first ISO 100 render of the 18 chromatic patches, define u as the squared length of (R−G, B−G) divided by that length squared plus Y². Project log2(target Y / first render Y) onto u with zero intercept. The slope was 0.151 EV. Use the bounded linear approximation 1 + 0.11 u times the correction strength for the added term only. This preserves gray and fades near black. A separate ISO 800 pair was added after tuning. See [measurements](../../../scripts/reference/README.md). Some individual patches still regress.
- The first .04 print veil flattened the indoor exposure regression. Limit white admixture to .018 at eight stops of underexposure. Use a mirrored 5×5 binomial spread to avoid a cross-shaped red impulse. The three published flash comparisons guide direction only. Neither coefficient is a film measurement.
- The private phone DNG decoded at full size with both looks. Its missing flash state left Snap output identical to alpha 9. The new flash branches still need paired field captures. No original or rendered photographs are included.
