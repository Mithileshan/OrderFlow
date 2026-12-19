create table orders(id uuid primary key,status text not null,created timestamptz default clock_timestamp());
create table order_items(order_id uuid primary key references orders,sku text not null,qty int not null check(qty>0),amount numeric(15,2) not null check(amount>0),scenario text not null);
create table idempotency_keys(token text primary key,order_id uuid unique not null references orders);
create table sagas(order_id uuid primary key references orders,deadline timestamptz not null,released boolean default false,voided boolean default false,reason text);
create index saga_timeout on sagas(deadline);
create table history(seq bigserial primary key,order_id uuid references orders,state text not null,reason text not null,created timestamptz default clock_timestamp());
create index timeline on history(order_id,seq);
