# Second architecture review · revised lines 1–35
The reviewer read both versions, the role, standard, baseline, previous reports and source. ZO-01 and IC-01 have changes in the plan.

- ZO10-03 Major (26, 34). Checking length misses equal-size edits. Validate against Library.editDigest with a digest over bytes actually read, before signing off the bundle.
- ZO10-04 Major (14, 34). Render.meteredRecipe can resolve light readings only during JPEG development. Carry those to SaveRecord and export, even after the input JPEG disappears.
- ZO-02 Nit (24, 33). Hold print and seed constant to assess falloff and spread separately.
