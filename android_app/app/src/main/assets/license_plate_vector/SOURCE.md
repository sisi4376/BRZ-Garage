# License-plate vector glyphs

`glyphs.json` contains 67 outlined glyphs used by the app's conventional
seven-character blue-plate renderer: 31 province abbreviations, A-Z and 0-9.

The paths were mechanically extracted from the outlined character samples in
Appendix B of a PDF-compatible Illustrator document titled "Chinese
license-plate vector chart" (marked `GA 36-2007`, Illustrator metadata dated
2022-04-02). The original Illustrator document is intentionally not included
in this repository. Run `tools/extract_license_plate_vectors.py` with a local
copy of that document to regenerate this asset and its visual preview.

For the conventional 440 mm x 140 mm layout used here, the province outlines
are fitted to the 45 mm x 90 mm character dimensions specified by GA 36-2018.
The extraction includes both free-form curves and rectangular strokes; the
latter are required for complete glyphs such as `川` and `云`.

Letters and digits share a 90 mm ink height. The extractor samples the
positive contours to measure each glyph and applies one transform to its
original curves and cutouts. The narrow glyphs `1` and `I` retain their
aspect ratio and are centered within the 45 mm slot.

Province contours are kept as compound paths with nonzero winding, matching
the source PDF's fill rule. Inner contours must stay in the same path as the
surrounding strokes; filling each separately turns counters such as those in
`京`, `晋` and `鲁` into solid ink. The Android Canvas and Harmony Canvas/SVG
renderers use the same contour data. Run `tools/export_harmony_plate_glyphs.py`
to export the JSON and SVG resources for Harmony.

The source file contains no explicit copyright or redistribution license in
its metadata. Consequently, this provenance note does not grant additional
rights to the source document or extracted artwork under the repository's
software license.
