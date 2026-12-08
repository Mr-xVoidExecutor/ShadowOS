-- Run once in Supabase SQL Editor.
create table if not exists public.shadowos_secrets (
    secret_name text primary key,
    encrypted_value text not null,
    updated_at timestamptz not null default now()
);

alter table public.shadowos_secrets enable row level security;

-- No client role may read/write secrets. The backend uses the service-role key
-- stored only in Render environment variables.
revoke all on table public.shadowos_secrets from anon, authenticated;
grant all on table public.shadowos_secrets to service_role;

create or replace function public.shadowos_secrets_touch_updated_at()
returns trigger language plpgsql as $$
begin
    new.updated_at = now();
    return new;
end;
$$;

drop trigger if exists shadowos_secrets_updated_at on public.shadowos_secrets;
create trigger shadowos_secrets_updated_at
before update on public.shadowos_secrets
for each row execute function public.shadowos_secrets_touch_updated_at();
