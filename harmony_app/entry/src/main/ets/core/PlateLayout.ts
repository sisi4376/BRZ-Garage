// Coordinates in the 440 × 140 mm artwork shared by the editor and both home views.
export function plateGlyphLeft(index: number): number {
  return 15.5 + index * 57 + (index >= 2 ? 22 : 0);
}

export const PLATE_DOT_X: number = 134.5;
