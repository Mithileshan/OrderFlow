create table payments(id uuid primary key,order_id uuid not null unique,amount numeric(15,2) not null check(amount>0),status text not null);
create table attempts(id bigserial primary key,payment_id uuid references payments,decision text,created timestamptz default now());
create table reversals(payment_id uuid primary key references payments,created timestamptz default now());
