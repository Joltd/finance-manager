alter table import_data_total alter column actual_value drop not null;
alter table import_data_total alter column actual_value drop default;
alter table import_data_total alter column actual_currency drop not null;
alter table import_data_total alter column actual_currency drop default;
-- every stored actual so far is the zero written by calculateTotals: the balance was never entered
update import_data_total set actual_value = null, actual_currency = null;
