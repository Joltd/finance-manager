-- One-time backfill of structured facts for the last year of history (CATEGORY_SUGGESTION.md, C-13, C-17).
-- The queue is drained by HistoryBackfillStartup on application start; dropped at stage 2.1.
create table history_backfill_queue(
    operation_data_id uuid primary key,
    foreign key (operation_data_id) references operation_data(id) on delete cascade
);

insert into history_backfill_queue(operation_data_id)
select d.id
from operations o
join operation_data d on d.id = o.operation_data_id
where o.date >= (current_date - interval '1 year')::date
  and btrim(d.raw) <> ''
  and coalesce(btrim(d.transaction_id), '') = ''
  and coalesce(btrim(d.mcc), '') = ''
  and coalesce(btrim(d.bank_type), '') = ''
  and coalesce(btrim(d.bank_category), '') = ''
  and coalesce(btrim(d.merchant), '') = ''
  and coalesce(btrim(d.counterparty), '') = ''
  and coalesce(btrim(d.purpose), '') = '';
