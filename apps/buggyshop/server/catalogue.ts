export interface Product {
  id: string;
  name: string;
  category: string;
  priceCents: number;
  description: string;
}

const p = (id: string, name: string, category: string, rupees: number, description: string): Product => ({
  id,
  name,
  category,
  priceCents: rupees * 100,
  description,
});

export const catalogue: readonly Product[] = [
  p('trail-backpack', 'Trail Backpack', 'Bags', 2500, 'A 28 litre pack with a padded back panel.'),
  p('canvas-tote', 'Canvas Tote', 'Bags', 499, 'Heavy cotton with an inside pocket.'),
  p('stoneware-mug', 'Stoneware Mug', 'Kitchen', 449, 'Glazed by hand. Holds 350 ml.'),
  p('enamel-mug', 'Enamel Mug', 'Kitchen', 349, 'Light and hard to break.'),
  p('desk-lamp', 'Desk Lamp', 'Home', 1499, 'Warm light with three levels.'),
  p('glass-mug', 'Glass Mug', 'Kitchen', 399, 'Double walled, so it stays cool to hold.'),
  p('wool-blanket', 'Wool Blanket', 'Home', 2199, 'Woven from recycled wool.'),
  p('espresso-mug', 'Espresso Mug', 'Kitchen', 299, 'Small and thick. Holds 80 ml.'),
  p('notebook', 'Dotted Notebook', 'Stationery', 249, '160 pages that lie flat.'),
  p('camping-mug', 'Camping Mug', 'Kitchen', 599, 'Steel, with a folding handle.'),
  p('soup-mug', 'Soup Mug', 'Kitchen', 549, 'Wide, with a lid. Holds 600 ml.'),
  p('fountain-pen', 'Fountain Pen', 'Stationery', 799, 'Steel nib, with a refillable cartridge.'),
  p('travel-mug', 'Travel Mug', 'Kitchen', 899, 'Leak proof. Keeps drinks hot for six hours.'),
  p('wall-clock', 'Wall Clock', 'Home', 1299, 'A silent movement and clear numbers.'),
  p('walnut-mug', 'Walnut Handle Mug', 'Kitchen', 1099, 'Porcelain with a walnut handle.'),
  p('water-bottle', 'Water Bottle', 'Kitchen', 699, 'Holds 750 ml and fits most bags.'),
];
