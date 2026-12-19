create table products(sku text primary key,name text not null);
create table stock(sku text primary key references products,available int not null check(available>=0));
create table adjustments(id bigserial primary key,sku text references stock,delta int not null,created timestamptz default now());
create table reservations(order_id uuid primary key,sku text not null,qty int not null check(qty>0),status text not null,expires timestamptz not null,request text not null);
create index expiry on reservations(expires) where status='HELD';
