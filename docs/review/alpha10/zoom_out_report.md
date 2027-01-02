# Initial review · original lines 1–26
Both independent reviewers read their role, the full proposal and the baseline. The architectural reviewer also read the zoom-out standard and source.

- ZO-01 Major (4, 6, 14, 25). SaveRecord and JPEG do not identify the developer revision. Exporting an older photo via alpha 10 could label a legacy rendering as current. Record renderer separately at JPEG creation, leave legacy unknown.
- ZO-02 Nit (11, 17, 24). Separate changes in falloff, red scattering and density from the print curve. Check each contribution before changing the alpha 9 behavior.
- IC-01 Major (14, 25). A failed write can still produce a readable ZIP with missing data. Write a completion record last. Protect partial outputs on failure, warn about sync and avoid cleanup that might delete unrelated files. Providers cannot guarantee remote removal.
