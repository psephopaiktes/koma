# Initial zoom out

Both reviewers read the full initial design, Film and SnapExposure.

## Architecture
- Z1 Major, lines 4, 9 and 22–25. Require red and blue patches at matched brightness over several exposures and measure table error. Gray tests alone could pass with negligible color response.
- Z2 Major, line 22. The overlapping scan bands already mix colors. Drop the extra neighbor mix unless an isolated test justifies it.
- Z3 Nit, lines 21–24. Keep the plan short and put numerical sampling details in a reference note. The repository has no equivalent scan pipeline. Reuse existing gate, seed and gamut handling.

## Contradictions
- I1 Major advisory, lines 22–25. A nonlinear grid can shift interpolated gray from .122201 to .122912. Extract color from the table and restore original luminance after interpolation. Preserve the signed input for the blend. Test values between nodes and outside gamut. The cost is an extra dot product, guarded division and fallback coverage.
