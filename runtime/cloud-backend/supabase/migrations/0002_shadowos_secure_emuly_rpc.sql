-- Durable encrypted Emuly token storage.
-- The raw agent token is Fernet-encrypted in the backend before reaching this API.
-- The additional storage key is held only as a Render secret; only its SHA-256 hash is stored here.
create schema if not exists private;
revoke all on schema private from public, anon, authenticated;

create table if not exists private.shadowos_storage_auth (
  singleton boolean primary key default true check (singleton),
  key_hash bytea not null
);
create table if not exists private.shadowos_secret_store (
  secret_name text primary key,
  encrypted_value text not null,
  updated_at timestamptz not null default now()
);
revoke all on private.shadowos_storage_auth, private.shadowos_secret_store from public, anon, authenticated;

create or replace function public.shadowos_store_secret(
  p_storage_key text, p_secret_name text, p_encrypted_value text
)
returns boolean
language plpgsql security definer set search_path = ''
as $$
begin
  if p_storage_key is null or p_secret_name <> 'emuly_agent_key'
     or length(p_encrypted_value) > 12000
     or not exists (
       select 1 from private.shadowos_storage_auth a
       where a.singleton = true
         and a.key_hash = extensions.digest(convert_to(p_storage_key,'UTF8'),'sha256')
     ) then
    raise exception 'unauthorized' using errcode = '42501';
  end if;
  insert into private.shadowos_secret_store(secret_name,encrypted_value)
  values (p_secret_name,p_encrypted_value)
  on conflict (secret_name) do update
    set encrypted_value=excluded.encrypted_value, updated_at=now();
  return true;
end;
$$;

create or replace function public.shadowos_read_secret(p_storage_key text, p_secret_name text)
returns text
language plpgsql security definer set search_path = ''
as $$
declare result text;
begin
  if p_storage_key is null or p_secret_name <> 'emuly_agent_key'
     or not exists (
       select 1 from private.shadowos_storage_auth a
       where a.singleton = true
         and a.key_hash = extensions.digest(convert_to(p_storage_key,'UTF8'),'sha256')
     ) then
    raise exception 'unauthorized' using errcode = '42501';
  end if;
  select encrypted_value into result
  from private.shadowos_secret_store where secret_name=p_secret_name;
  return result;
end;
$$;

revoke all on function public.shadowos_store_secret(text,text,text) from public, authenticated;
revoke all on function public.shadowos_read_secret(text,text) from public, authenticated;
grant execute on function public.shadowos_store_secret(text,text,text) to anon;
grant execute on function public.shadowos_read_secret(text,text) to anon;
