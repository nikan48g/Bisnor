-- Recovery codes are account-bound, randomly generated, and never stored in clear text.
create table public.account_recovery_codes (
    account_id uuid not null references auth.users(id) on delete cascade,
    code_hash text not null,
    primary key (account_id, code_hash)
);
alter table public.account_recovery_codes enable row level security;
revoke all on public.account_recovery_codes from public, anon, authenticated;

create function public.issue_account_recovery_codes()
returns text[]
language plpgsql security definer set search_path = ''
as $$
declare
    account uuid := auth.uid();
    codes text[];
begin
    if account is null or (auth.jwt()->>'aal') is distinct from 'aal2' or not exists (
        select 1 from auth.mfa_factors where user_id = account and status = 'verified'
    ) then
        raise exception 'Authenticator verification required' using errcode = '42501';
    end if;

    perform pg_advisory_xact_lock(hashtextextended(account::text, 0));
    delete from public.account_recovery_codes where account_id = account;
    select array_agg(encode(extensions.gen_random_bytes(16), 'hex'))
        into codes from generate_series(1, 8);
    insert into public.account_recovery_codes (account_id, code_hash)
        select account, encode(extensions.digest(code, 'sha256'), 'hex') from unnest(codes) as code;
    return codes;
end;
$$;
revoke all on function public.issue_account_recovery_codes() from public, anon, authenticated;
grant execute on function public.issue_account_recovery_codes() to authenticated;

create function public.consume_account_recovery_code(alias_email text, code_hash text)
returns uuid
language sql security definer set search_path = ''
as $$
    delete from public.account_recovery_codes as c
    using auth.users as u
    where c.account_id = u.id and u.email = alias_email
        and c.code_hash = consume_account_recovery_code.code_hash
        and exists (select 1 from auth.mfa_factors as f where f.user_id = u.id and f.status = 'verified')
    returning c.account_id;
$$;
revoke all on function public.consume_account_recovery_code(text, text) from public, anon, authenticated;
grant execute on function public.consume_account_recovery_code(text, text) to service_role;

-- Legacy clients can still sign in, but cannot read or write a protected profile at AAL1.
create function public.account_meets_authenticator_requirement()
returns boolean language sql stable security definer set search_path = ''
as $$
    select (auth.jwt()->>'aal') = 'aal2' or not exists (
        select 1 from auth.mfa_factors where user_id = auth.uid() and status = 'verified'
    );
$$;
revoke all on function public.account_meets_authenticator_requirement() from public, anon, authenticated;
grant execute on function public.account_meets_authenticator_requirement() to authenticated;
create policy profile_authenticator_required on public.profiles
as restrictive for all to authenticated
using ((select public.account_meets_authenticator_requirement()))
with check ((select public.account_meets_authenticator_requirement()));

create function public.account_security_setup_available()
returns boolean language sql stable set search_path = ''
as $$ select auth.uid() is not null; $$;
revoke all on function public.account_security_setup_available() from public, anon, authenticated;
grant execute on function public.account_security_setup_available() to authenticated;
