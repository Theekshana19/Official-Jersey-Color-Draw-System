/**
 * Mirrors JerseyColourDto from docs/02-api-contract.md §2.
 *
 * The wheel is built from this data, never from a traced image. Replacing the colour set — which
 * the committee will do once the real Draco jersey designs are numbered — must require no code
 * change beyond the data below.
 */
export interface JerseyColour {
  id: number;
  /** 1..N. Drives the wheel segment index: segment index = colourNumber - 1. */
  colourNumber: number;
  name: string;
  primaryHex: string;
  secondaryHex: string;
  /** Text/detail colour, chosen per colour so numbers stay legible on light and dark segments. */
  accentHex: string;
  frontImageUrl: string | null;
  backImageUrl: string | null;
}

const c = (
  colourNumber: number,
  name: string,
  primaryHex: string,
  secondaryHex: string,
  accentHex: string,
): JerseyColour => ({
  id: colourNumber,
  colourNumber,
  name,
  primaryHex,
  secondaryHex,
  accentHex,
  frontImageUrl: null,
  backImageUrl: null,
});

/**
 * Development colour set — twenty slots, replaceable by an admin later.
 *
 * These mirror the twenty official Draco designs, so mock mode looks like the real ceremony. They are
 * <em>not</em> the source of truth: the API sends the colour records from the database, artwork URL included,
 * and every surface uses those. This array exists only for MockDrawService, which has no backend to ask.
 */
export const DEVELOPMENT_COLOURS: readonly JerseyColour[] = [
  c(1, 'Deep Purple', '#100030', '#060018', '#7B5BD6'),
  c(2, 'Royal Blue', '#0030A0', '#00206E', '#FFFFFF'),
  c(3, 'Orange', '#E05000', '#A83B00', '#FFFFFF'),
  c(4, 'Forest Green', '#003010', '#00200A', '#7FD43A'),
  c(5, 'Red', '#C8102E', '#8A0A1A', '#FFFFFF'),
  c(6, 'Purple', '#201060', '#140A40', '#9B87E8'),
  c(7, 'Royal Blue / Gold', '#0060B0', '#00447E', '#E8C24A'),
  c(8, 'Navy Blue', '#001030', '#000A20', '#6E90D6'),
  c(9, 'Mustard Gold', '#D09000', '#9A6A00', '#15181D'),
  c(10, 'Lime Green', '#B0C010', '#7E8A0B', '#15181D'),
  c(11, 'Magenta', '#A00040', '#70002C', '#FF6FA8'),
  c(12, 'Bright Purple', '#401070', '#2A0A4C', '#B79BF0'),
  c(13, 'Teal', '#005060', '#003842', '#6FD0E0'),
  c(14, 'Dark Teal', '#002030', '#001420', '#3FA8C0'),
  c(15, 'Yellow / Mustard', '#E0A000', '#A87700', '#15181D'),
  c(16, 'Dark Green / Gold', '#003020', '#002016', '#C9A227'),
  c(17, 'Navy Blue / Orange', '#001030', '#000A20', '#E8722C'),
  c(18, 'Deep Purple / Gold', '#201040', '#14082A', '#D8A93A'),
  c(19, 'Mint Turquoise', '#60B0B0', '#438080', '#15181D'),
  c(20, 'Black / Gold', '#141419', '#000000', '#E0A030'),
];
