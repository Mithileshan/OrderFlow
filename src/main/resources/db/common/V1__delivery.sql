create table outbox(id uuid primary key,aggregate_id uuid not null,topic text not null,body text not null,sequence bigserial unique,created timestamptz default now(),sent timestamptz,attempts int not null default 0,due timestamptz not null default now(),error text);
create index pending on outbox(due,sequence) where sent is null;
create table processed_events(id uuid primary key,aggregate_id uuid not null,processed timestamptz default now());
create table dead_letters(id uuid primary key,body text not null,received timestamptz default now(),replayed timestamptz);
