-- Starting catalog: the household's regular items, so autocomplete, "usuals" and categories
-- work from day one. times_added = roughly three months of purchases (times per month x 3, min 1);
-- real use then reshapes the ranking.
--
-- Run after schema.sql. Safe to re-run, and safe on a catalog that's already in use: it keeps
-- learned counts (taking the larger), sets these items' categories, fills in usual quantities
-- that are blank, and removes catalog entries nobody has ever added plus the never-suggest list.

insert into public.catalog as c (item, category, default_quantity, times_added) values
  -- Fruit & Veg
  ('Bananas', 'Fruit & Veg', '6', 12),
  ('Apples', 'Fruit & Veg', '', 3),
  ('Kiwis', 'Fruit & Veg', '6', 3),
  ('Strawberries', 'Fruit & Veg', '1 punnet', 2),
  ('Onions', 'Fruit & Veg', '3', 9),
  ('Red onions', 'Fruit & Veg', '2', 2),
  ('Red peppers', 'Fruit & Veg', '3', 9),
  ('Celery', 'Fruit & Veg', '1 head', 3),
  ('Garlic', 'Fruit & Veg', '1 bulb', 6),
  ('Jalapeños', 'Fruit & Veg', '2', 2),
  ('Red chillies', 'Fruit & Veg', '', 2),
  ('Limes', 'Fruit & Veg', '2', 2),
  ('Ginger', 'Fruit & Veg', '', 1),
  ('Mushrooms', 'Fruit & Veg', '250g', 3),
  ('Spinach', 'Fruit & Veg', '1 bag', 2),
  ('Carrots', 'Fruit & Veg', '', 3),
  ('Potatoes', 'Fruit & Veg', '', 3),
  ('Baby potatoes', 'Fruit & Veg', '1 bag', 2),
  ('Green beans', 'Fruit & Veg', '', 2),
  ('Cucumber', 'Fruit & Veg', '1', 3),
  ('Salad leaves', 'Fruit & Veg', '1 bag', 2),
  -- Dairy & Eggs
  ('Eggs', 'Dairy & Eggs', '12', 15),
  ('Low-fat milk', 'Dairy & Eggs', '2L', 12),
  ('High-protein milk', 'Dairy & Eggs', '1L', 9),
  ('0% Greek yogurt', 'Dairy & Eggs', '1 large tub', 9),
  ('Low-fat cottage cheese', 'Dairy & Eggs', '1 tub', 6),
  ('Dunnes protein yogurt pouches', 'Dairy & Eggs', '4', 9),
  ('Skyr', 'Dairy & Eggs', '', 6),
  ('Butter', 'Dairy & Eggs', '', 2),
  ('Parmesan', 'Dairy & Eggs', '', 1),
  -- Meat & Fish
  ('Chicken breast', 'Meat & Fish', '1kg', 9),
  ('Lean beef mince', 'Meat & Fish', '750g', 5),
  ('Mallon''s turkey sausages', 'Meat & Fish', '1 pack', 6),
  ('Turkey bacon', 'Meat & Fish', '1 pack', 2),
  ('Cooking chorizo', 'Meat & Fish', '1 pack', 2),
  ('Smoked salmon', 'Meat & Fish', '1 pack', 2),
  ('Salmon fillets', 'Meat & Fish', '2', 2),
  ('Stewing beef', 'Meat & Fish', '', 1),
  -- Chilled & Deli
  ('Salmon sushi', 'Chilled & Deli', '', 8),
  ('Chicken tikka pieces', 'Chilled & Deli', '1 pack', 2),
  ('Hummus', 'Chilled & Deli', '1 tub', 2),
  ('Fresh soup', 'Chilled & Deli', '', 2),
  ('Garlic baguette', 'Chilled & Deli', '1', 2),
  -- Bakery
  ('Brennan''s Be Good wholemeal', 'Bakery', '1 loaf', 12),
  ('Sourdough loaf', 'Bakery', '1', 3),
  ('Flour tortillas', 'Bakery', '', 2),
  -- Pantry
  ('Kellogg''s Bran Flakes', 'Pantry', '1 box', 9),
  ('Heinz Beanz No Added Sugar', 'Pantry', '4 tins', 9),
  ('Chopped tomatoes', 'Pantry', '4 tins', 6),
  ('Basmati rice', 'Pantry', '1kg', 3),
  ('Jasmine rice', 'Pantry', '1kg', 1),
  ('Long-grain rice', 'Pantry', '1kg', 1),
  ('Spaghetti', 'Pantry', '500g', 2),
  ('Pasta shells', 'Pantry', '500g', 1),
  ('Kidney beans', 'Pantry', '2 tins', 2),
  ('Black beans', 'Pantry', '1 tin', 2),
  ('Chickpeas', 'Pantry', '1 tin', 2),
  ('Red lentils', 'Pantry', '500g', 1),
  ('Tinned tuna', 'Pantry', '', 2),
  ('Patak''s curry sauce', 'Pantry', '1 jar', 1),
  ('Chicken stock pots', 'Pantry', '', 3),
  ('Beef stock pots', 'Pantry', '', 2),
  ('Tomato purée', 'Pantry', '1 tube', 1),
  ('Olive oil', 'Pantry', '', 2),
  ('Cornflour', 'Pantry', '', 1),
  ('Cajun seasoning', 'Pantry', '', 1),
  ('Smoked paprika', 'Pantry', '', 1),
  ('Ground cumin', 'Pantry', '', 1),
  ('Ground coriander', 'Pantry', '', 1),
  ('Garlic powder', 'Pantry', '', 1),
  ('Dried oregano', 'Pantry', '', 1),
  ('Chilli powder', 'Pantry', '', 1),
  ('Garam masala', 'Pantry', '', 1),
  ('Peanut butter', 'Pantry', '1 jar', 3),
  ('Chia seeds', 'Pantry', '', 1),
  ('Granola', 'Pantry', '', 2),
  ('Scarlet hot sauce', 'Pantry', '', 1),
  ('Sriracha', 'Pantry', '', 1),
  ('Tabasco', 'Pantry', '', 1),
  ('Old El Paso salsa', 'Pantry', '1 jar', 1),
  ('Light mayonnaise', 'Pantry', '', 1),
  ('Bulk unflavoured whey', 'Pantry', '', 2),
  ('Bulk creatine', 'Pantry', '', 1),
  -- Frozen
  ('Frozen mixed berries', 'Frozen', '1 bag', 3),
  ('Frozen mango', 'Frozen', '1 bag', 2),
  ('Frozen peas', 'Frozen', '1 bag', 2),
  -- Drinks
  ('FIZZIQUE', 'Drinks', '6', 12),
  ('Coke Zero', 'Drinks', '', 3),
  ('VitHit', 'Drinks', '', 3),
  ('Ground coffee', 'Drinks', '', 3),
  ('Peppermint tea', 'Drinks', '1 box', 1),
  ('Alcohol-free beer', 'Drinks', '', 3),
  ('Red wine', 'Drinks', '1 bottle', 6),
  ('Guinness', 'Drinks', '4 pack', 2),
  ('Irish whiskey', 'Drinks', '1 bottle', 1),
  -- Snacks
  ('Lentil chips', 'Snacks', '', 2),
  ('Crackers', 'Snacks', '', 2),
  -- Household
  ('Bin liners', 'Household', '1 roll', 3),
  ('Kitchen roll', 'Household', '', 3),
  ('Coffee filters', 'Household', '1 pack', 1),
  ('Freezer bags', 'Household', '1 box', 1),
  -- Baby & Pet
  ('Cat food pouches', 'Baby & Pet', '', 6),
  ('Cat litter', 'Baby & Pet', '', 3)
on conflict (name_key) do update set
  item             = excluded.item,
  category         = excluded.category,
  default_quantity = case when c.default_quantity = '' then excluded.default_quantity else c.default_quantity end,
  times_added      = greatest(c.times_added, excluded.times_added);

-- Never suggest these, and drop never-used generic entries.
delete from public.catalog where name_key in (select public.norm_name(x) from unnest(array['Broccoli']) x);
delete from public.catalog where times_added = 0;
