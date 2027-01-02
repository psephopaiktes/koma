**What this proposes**

Alpha 10 changes how the camera develops RAW captures and explicit edits. It adjusts daylight tones and colors toward a DSLR chart and raises Snap’s black level for severely underexposed shots taken without flash. A photographer can export up to four retained originals with available JPEGs and settings in a ZIP.

**How the existing system works, per this document**

Alpha 9 boosts daylight saturation uniformly and makes weak Snap exposures darker. Both looks request RAW where supported, and the RAW switch determines whether the original is kept. Missing or unreadable RAW falls back to a labeled JPEG path. The gallery already exports retained originals.

**Findings**

- **C10-01 · Major · Lines 9, 11, 17, 23.** The references lack links or exact filenames, chart identifiers and patch correspondence. A newcomer cannot identify the precise training and held-out images or reproduce the comparison.
- **C10-02 · Major · Lines 17, 23–24.** The acceptance checks leave “perceptual patch error,” “stable manual exposure,” “near black” and “bounded” without a metric or tolerance. Readers could reach different release decisions from the same measurements.
- **C10-03 · Major · Lines 6, 23–24.** The document never explicitly maps the daylight look to `CAMERA` or explains what `CameraLight`, the existing meter and the measured exposure ratio contribute. The baseline for counting ambient deficit stops and the point where edit EV enters the calculation remain unclear.
- **C10-04 · Nit · Lines 14, 25.** The existing size limits and conditions for a stale selection are unspecified. A short definition or a pointer to the relevant checks would make export behavior easier to verify.
