# Feature review · lines 1–18
Three fresh readers checked the specified feature range, baseline and respective roles. The design and structural reviewers read the feature standard.

## Design
- DE10-1 Major (9, 17). Define the input paired to each chart patch, normalization, error and neutral tolerance. A transform comparison cannot validate a phone sensor.
- DE10-2 Major (6, 14, 17). Define the snapshot point to prevent cross-pairing after edits, trash or restoration. State missing and unknown metadata. Test changed and deleted inputs.
- DE10-3 Major (14, 17). Bound memory and handle insufficient storage, partial archives, disappearing originals and cancellation.
- DE10-4 Major (11, 17). Comparing two changes at once cannot disprove a blanket fade. Sweep exposure with fixed inputs, daylight and missing-data controls.

## Structure
- ST10-01 Major (6–17). Show the shared renderer, preview, output and SaveRecord flow for paired export.
- ST10-02 Major (13–17). Bound temporary storage and sensitive output during failure.

## Style
- ST-01 Major (17). Quantify the error, neutral, exposure, edge and saturation gates.
- ST-02 Major (14, 17). Separate the user's choice to export from the project's fixture policy.
- ST-03 Major (4, 9, 11). Describe alpha 9, the particular chart and the flash comparisons with precise sources.
- ST-04 Nit (11). Remove unspecific claims on scattering and grain.
- ST-05 Nit (6). Distinguish the RAW retention switch and DNG input.
