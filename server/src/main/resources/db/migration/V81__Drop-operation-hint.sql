-- hint embeddings are dropped from import and operations (CATEGORY_SUGGESTION.md, C-33)

-- the EMBEDDING import stage is gone: an import stuck in it is marked failed
update import_data
set parsing_status = 'FAILED',
    message = 'Import was interrupted'
where parsing_status = 'EMBEDDING';

-- operation_data.hint_id was the last reference to embeddings: its foreign key and unique constraint go with it
alter table operation_data drop column hint_id;

-- the table and pgvector stay for future use, the stored hint vectors are not needed any more (CQ-07)
delete from embeddings;
