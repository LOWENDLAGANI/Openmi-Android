-- Complete Payments, Intents, SociaBuzz Webhook Events, Receipts Storage & Review RPCs
-- Synced with the live Openmi Supabase project (idempotent & non-destructive).

-- 1. Ensure app_settings financial KPI & captcha columns exist
alter table public.app_settings
    add column if not exists cogs_usd_per_million_units numeric not null default 0.5,
    add column if not exists myr_per_usd numeric not null default 4.45,
    add column if not exists sociabuzz_tolerance_myr numeric not null default 2.00,
    add column if not exists captcha_enabled boolean not null default true;

-- 2. Payment Requests table
create table if not exists public.payment_requests (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references auth.users(id) on delete cascade,
    plan_id text not null,
    amount_myr numeric not null,
    reference text not null,
    note text not null default '',
    receipt_path text null,
    status text not null default 'pending',
    credit_granted bigint not null default 0,
    decided_by text null,
    decided_at timestamptz null,
    decision_note text not null default '',
    source text not null default 'manual_receipt',
    intent_code text null,
    created_at timestamptz not null default now()
);

create index if not exists idx_payment_requests_user_created
    on public.payment_requests (user_id, created_at desc);

create index if not exists idx_payment_requests_status_created
    on public.payment_requests (status, created_at desc);

alter table public.payment_requests enable row level security;
revoke all on public.payment_requests from public, anon, authenticated;
grant select on public.payment_requests to authenticated;
grant select, insert, update, delete on public.payment_requests to service_role;

drop policy if exists "users_read_own_payment_requests" on public.payment_requests;
create policy "users_read_own_payment_requests"
    on public.payment_requests
    for select
    to authenticated
    using (user_id = auth.uid());

-- 3. Payment Intents table (OM-XXXXXX codes)
create table if not exists public.payment_intents (
    id uuid primary key default gen_random_uuid(),
    code text not null unique,
    user_id uuid not null references auth.users(id) on delete cascade,
    plan_id text not null,
    expected_myr numeric not null default 0,
    status text not null default 'pending',
    payment_request_id uuid null references public.payment_requests(id) on delete set null,
    created_at timestamptz not null default now(),
    expires_at timestamptz not null default (now() + interval '2 hours')
);

create index if not exists idx_payment_intents_user_created
    on public.payment_intents (user_id, created_at desc);

alter table public.payment_intents enable row level security;
revoke all on public.payment_intents from public, anon, authenticated;
grant select on public.payment_intents to authenticated;
grant select, insert, update, delete on public.payment_intents to service_role;

drop policy if exists "users_read_own_payment_intents" on public.payment_intents;
create policy "users_read_own_payment_intents"
    on public.payment_intents
    for select
    to authenticated
    using (user_id = auth.uid());

-- 4. SociaBuzz Webhook Events table (idempotency & audit trail)
create table if not exists public.sociabuzz_webhook_events (
    id uuid primary key default gen_random_uuid(),
    external_id text not null unique,
    event_status text not null,
    amount_raw numeric null,
    currency text null,
    supporter_name text null,
    supporter_email text null,
    message text null,
    intent_code text null,
    matched_user_id uuid null,
    payment_request_id uuid null references public.payment_requests(id) on delete set null,
    raw_payload jsonb not null default '{}'::jsonb,
    created_at timestamptz not null default now()
);

alter table public.sociabuzz_webhook_events enable row level security;
revoke all on public.sociabuzz_webhook_events from public, anon, authenticated;
grant select, insert, update, delete on public.sociabuzz_webhook_events to service_role;

-- 5. Private Storage Bucket for Payment Receipts (5 MB max, PNG/JPEG/WEBP/PDF)
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
    'receipts',
    'receipts',
    false,
    5242880,
    array['image/png', 'image/jpeg', 'image/webp', 'application/pdf']
)
on conflict (id) do update
set public = false,
    file_size_limit = 5242880,
    allowed_mime_types = array['image/png', 'image/jpeg', 'image/webp', 'application/pdf'];

-- 6. Atomic RPC: review_payment_request
CREATE OR REPLACE FUNCTION public.review_payment_request(p_id uuid, p_decision text, p_note text DEFAULT ''::text, p_credit bigint DEFAULT NULL::bigint, p_decided_by text DEFAULT 'admin'::text, p_override_plan_id text DEFAULT NULL::text)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public'
AS $function$
declare
    v_now timestamptz := now();
    v_today date := (v_now at time zone 'utc')::date;
    v_req public.payment_requests%rowtype;
    v_effective_plan text;
    v_days integer := 0;
    v_bundle_units bigint := 0;
    v_credit bigint := 0;
    v_gross_units bigint := 0;
    v_debt_paid bigint := 0;
    v_net_units bigint := 0;
    v_paid_daily integer := 15;
    v_free_daily integer := 6;
    v_coin_quota_units bigint := 250000;
    v_pass_15_quota bigint := 2500000;
    v_pass_30_quota bigint := 5000000;
    v_ultra_30_quota bigint := 15000000;
    v_user public.user_credits%rowtype;
    v_is_active_pass boolean := false;
    v_current_remaining bigint := 0;
    v_new_paid_until timestamptz;
    v_new_ultra_until timestamptz;
    v_new_balance bigint;
    v_clean_note text := left(trim(coalesce(p_note, '')), 500);
begin
    if p_decision not in ('approved', 'rejected', 'converted') then
        raise exception 'Decision must be approved, rejected, or converted.';
    end if;

    select * into v_req
    from public.payment_requests
    where id = p_id
    for update;

    if not found then
        raise exception 'Payment request not found.';
    end if;

    if v_req.status <> 'pending' then
        raise exception 'Payment request has already been %.', v_req.status;
    end if;

    select
        coalesce(free_daily_credits, 6),
        coalesce(paid_daily_credits, 15),
        coalesce(coin_quota_units, 250000),
        coalesce(pass_15_quota, 2500000),
        coalesce(pass_30_quota, 5000000),
        coalesce(ultra_30_quota, 15000000)
    into
        v_free_daily,
        v_paid_daily,
        v_coin_quota_units,
        v_pass_15_quota,
        v_pass_30_quota,
        v_ultra_30_quota
    from public.app_settings
    where id = 1;

    v_effective_plan := v_req.plan_id;
    if p_decision = 'approved' and p_override_plan_id is not null and trim(p_override_plan_id) <> '' then
        if trim(p_override_plan_id) not in ('pass-15', 'pass-30', 'ultra-30', 'wallet-topup') then
            raise exception 'Override plan must be pass-15, pass-30, ultra-30, or wallet-topup.';
        end if;
        v_effective_plan := trim(p_override_plan_id);
        if v_effective_plan <> v_req.plan_id then
            v_clean_note := left(
                case
                    when v_clean_note <> '' then format('Adjusted from %s to %s. %s', v_req.plan_id, v_effective_plan, v_clean_note)
                    else format('Adjusted from %s to %s', v_req.plan_id, v_effective_plan)
                end,
                500
            );
        end if;
    end if;

    if v_effective_plan = 'pass-15' then
        v_days := 15;
        v_bundle_units := v_pass_15_quota;
    elsif v_effective_plan = 'pass-30' then
        v_days := 30;
        v_bundle_units := v_pass_30_quota;
    elsif v_effective_plan = 'ultra-30' then
        v_days := 30;
        v_bundle_units := v_ultra_30_quota;
    elsif v_effective_plan = 'wallet-topup' then
        v_days := 0;
        v_bundle_units := 0;
    else
        raise exception 'Unsupported plan_id: %', v_effective_plan;
    end if;

    if p_decision = 'converted' or (p_decision = 'approved' and v_effective_plan = 'wallet-topup') then
        -- Auto-convert directly into spendable quota_wallet units (250k units per RM 1).
        if p_credit is not null and p_credit > 0 then
            v_credit := least(100000, p_credit);
            v_gross_units := v_credit * v_coin_quota_units;
        else
            v_gross_units := greatest(0, floor(coalesce(v_req.amount_myr, 0) * v_coin_quota_units)::bigint);
            v_credit := greatest(1, floor(coalesce(v_req.amount_myr, 0))::bigint);
        end if;

        if v_gross_units <= 0 then
            raise exception 'Please enter a positive amount to credit.';
        end if;

        insert into public.user_credits (user_id, plan, balance, wallet_credit, last_reset_date, updated_at)
        values (v_req.user_id, 'free', v_free_daily, 0, v_today, v_now)
        on conflict (user_id) do nothing;

        select * into v_user
        from public.user_credits
        where user_id = v_req.user_id
        for update;

        v_debt_paid := least(v_user.debt_units, v_gross_units);
        v_net_units := v_gross_units - v_debt_paid;

        update public.user_credits
        set quota_wallet = quota_wallet + v_net_units,
            debt_units = debt_units - v_debt_paid,
            has_paid = true,
            updated_at = v_now
        where user_id = v_req.user_id;

        v_new_paid_until := v_user.paid_until;

        insert into public.credit_ledger (
            user_id, kind, daily_delta, wallet_delta, coin_delta, unit_delta, reference, note
        )
        values (
            v_req.user_id,
            'payment_convert',
            0,
            0,
            0,
            v_gross_units,
            'receipt:' || v_req.id::text,
            case
                when v_debt_paid > 0 then format('PAYG top-up (%s): +%s units (%s settled debt, +%s wallet)%s', v_effective_plan, v_gross_units, v_debt_paid, v_net_units, case when v_clean_note <> '' then ' — ' || v_clean_note else '' end)
                else format('PAYG top-up (%s): +%s units%s', v_effective_plan, v_gross_units, case when v_clean_note <> '' then ' — ' || v_clean_note else '' end)
            end
        );
    elsif p_decision = 'approved' then
        -- Paid passes grant duration-based unit bundles (no upfront bonus coins by default).
        v_credit := least(100000, greatest(0, coalesce(p_credit, 0)));

        insert into public.user_credits (user_id, plan, balance, wallet_credit, last_reset_date, updated_at)
        values (v_req.user_id, 'free', v_free_daily, 0, v_today, v_now)
        on conflict (user_id) do nothing;

        select * into v_user
        from public.user_credits
        where user_id = v_req.user_id
        for update;

        v_is_active_pass := (v_user.ultra_until is not null and v_user.ultra_until > v_now)
            or (v_user.paid_until is not null and v_user.paid_until > v_now);
        v_current_remaining := case when v_is_active_pass then greatest(0, v_user.pass_quota_remaining) else 0 end;

        v_debt_paid := least(v_user.debt_units, v_bundle_units);
        v_net_units := v_bundle_units - v_debt_paid;

        if v_effective_plan = 'ultra-30' then
            v_new_ultra_until := greatest(coalesce(v_user.ultra_until, v_now), v_now) + make_interval(days => v_days);
            v_new_paid_until := greatest(coalesce(v_user.paid_until, v_now), v_new_ultra_until);
            v_new_balance := greatest(v_user.balance, v_paid_daily * 10);

            update public.user_credits
            set plan = 'ultra',
                ultra_until = v_new_ultra_until,
                paid_until = v_new_paid_until,
                has_paid = true,
                wallet_credit = wallet_credit + v_credit,
                pass_quota_remaining = v_current_remaining + v_net_units,
                pass_quota_total = v_current_remaining + v_bundle_units,
                debt_units = debt_units - v_debt_paid,
                balance = v_new_balance,
                last_reset_date = v_today,
                updated_at = v_now
            where user_id = v_req.user_id;
        else
            v_new_paid_until := greatest(coalesce(v_user.paid_until, v_now), v_now) + make_interval(days => v_days);
            v_new_balance := greatest(v_user.balance, v_paid_daily);

            update public.user_credits
            set plan = case when ultra_until is not null and ultra_until > v_now then 'ultra' else 'paid' end,
                paid_until = v_new_paid_until,
                has_paid = true,
                wallet_credit = wallet_credit + v_credit,
                pass_quota_remaining = v_current_remaining + v_net_units,
                pass_quota_total = v_current_remaining + v_bundle_units,
                debt_units = debt_units - v_debt_paid,
                balance = v_new_balance,
                last_reset_date = v_today,
                updated_at = v_now
            where user_id = v_req.user_id;
        end if;

        insert into public.credit_ledger (
            user_id, kind, daily_delta, wallet_delta, coin_delta, unit_delta, reference, note
        )
        values (
            v_req.user_id,
            'topup',
            v_new_balance - v_user.balance,
            v_credit,
            v_credit,
            v_bundle_units,
            'receipt:' || v_req.id::text,
            case
                when v_debt_paid > 0 then format('Approved %s (+%s days, +%s units, %s debt settled)', v_effective_plan, v_days, v_net_units, v_debt_paid)
                else format('Approved %s (+%s days, +%s units)', v_effective_plan, v_days, v_bundle_units)
            end
        );
    else
        v_credit := 0;
    end if;

    update public.payment_requests
    set plan_id = v_effective_plan,
        status = p_decision,
        credit_granted = v_credit,
        decided_by = coalesce(nullif(trim(p_decided_by), ''), 'admin'),
        decided_at = v_now,
        decision_note = v_clean_note
    where id = p_id
    returning * into v_req;

    if p_decision in ('approved', 'converted') then
        update public.payment_intents
        set status = 'fulfilled',
            payment_request_id = coalesce(payment_request_id, v_req.id)
        where payment_request_id = v_req.id
           or (v_req.intent_code is not null and code = v_req.intent_code);
    end if;

    return jsonb_build_object(
        'request', to_jsonb(v_req),
        'id', p_id,
        'status', p_decision,
        'plan_id', v_effective_plan,
        'credit_granted', v_credit,
        'units_granted', case when v_effective_plan = 'wallet-topup' or p_decision = 'converted' then v_gross_units else v_bundle_units end,
        'debt_settled', v_debt_paid,
        'paid_until', v_new_paid_until
    );
end;
$function$;

revoke all on function public.review_payment_request(uuid, text, text, bigint, text, text) from public, anon, authenticated;
grant execute on function public.review_payment_request(uuid, text, text, bigint, text, text) to service_role;

-- 7. Atomic RPC: process_sociabuzz_webhook
CREATE OR REPLACE FUNCTION public.process_sociabuzz_webhook(p_external_id text, p_amount numeric, p_currency text, p_supporter_name text DEFAULT ''::text, p_supporter_email text DEFAULT ''::text, p_message text DEFAULT ''::text, p_intent_code text DEFAULT NULL::text, p_raw_payload jsonb DEFAULT '{}'::jsonb)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public'
AS $function$
declare
    v_now timestamptz := now();
    v_today date := (v_now at time zone 'utc')::date;
    v_ext_id text := left(trim(coalesce(p_external_id, '')), 120);
    v_currency text := upper(trim(coalesce(p_currency, '')));
    v_email text := lower(trim(coalesce(p_supporter_email, '')));
    v_code text := upper(trim(coalesce(p_intent_code, '')));
    v_tolerance numeric(10, 2) := 2.00;
    v_free_daily integer := 6;
    v_paid_daily integer := 15;
    v_coin_quota_units bigint := 250000;
    v_pass_15_quota bigint := 2500000;
    v_pass_30_quota bigint := 5000000;
    v_ultra_30_quota bigint := 15000000;
    v_intent public.payment_intents%rowtype;
    v_has_intent boolean := false;
    v_user_id uuid := null;
    v_plan_id text := null;
    v_expected_myr numeric(10, 2) := null;
    v_days integer := 0;
    v_bundle_units bigint := 0;
    v_gross_units bigint := 0;
    v_debt_paid bigint := 0;
    v_net_units bigint := 0;
    v_existing_req public.payment_requests%rowtype;
    v_recent_manual public.payment_requests%rowtype;
    v_req public.payment_requests%rowtype;
    v_user public.user_credits%rowtype;
    v_is_active_pass boolean := false;
    v_current_remaining bigint := 0;
    v_new_paid_until timestamptz;
    v_new_ultra_until timestamptz;
    v_new_balance bigint;
    v_flag_reason text := null;
    v_event_status text := 'unmatched';
begin
    if v_ext_id = '' then
        raise exception 'external_id is required.';
    end if;

    if exists (select 1 from public.sociabuzz_webhook_events where external_id = v_ext_id) then
        return jsonb_build_object(
            'status', 'duplicate_event',
            'external_id', v_ext_id
        );
    end if;

    select
        coalesce(sociabuzz_tolerance_myr, 2.00),
        coalesce(free_daily_credits, 6),
        coalesce(paid_daily_credits, 15),
        coalesce(coin_quota_units, 250000),
        coalesce(pass_15_quota, 2500000),
        coalesce(pass_30_quota, 5000000),
        coalesce(ultra_30_quota, 15000000)
    into
        v_tolerance,
        v_free_daily,
        v_paid_daily,
        v_coin_quota_units,
        v_pass_15_quota,
        v_pass_30_quota,
        v_ultra_30_quota
    from public.app_settings
    where id = 1;

    -- 1. Primary match: OM-XXXXXX payment intent code.
    if v_code <> '' then
        select * into v_intent
        from public.payment_intents
        where code = v_code
        for update;

        if found then
            v_has_intent := true;
            v_user_id := v_intent.user_id;
            v_plan_id := v_intent.plan_id;
            v_expected_myr := v_intent.expected_myr;

            if v_intent.status = 'fulfilled' then
                insert into public.sociabuzz_webhook_events (
                    external_id, event_status, amount_raw, currency, supporter_name,
                    supporter_email, message, intent_code, matched_user_id,
                    payment_request_id, raw_payload
                ) values (
                    v_ext_id, 'duplicate_already_approved', p_amount, v_currency,
                    p_supporter_name, v_email, p_message, v_code, v_user_id,
                    v_intent.payment_request_id, p_raw_payload
                );
                return jsonb_build_object(
                    'status', 'duplicate_already_approved',
                    'external_id', v_ext_id,
                    'intent_code', v_code
                );
            end if;
        end if;
    end if;

    -- 2. Fallback match: supporter email -> auth.users.
    if v_user_id is null and v_email <> '' then
        select id into v_user_id
        from auth.users
        where lower(email) = v_email
        limit 1;

        if v_user_id is not null then
            select * into v_intent
            from public.payment_intents
            where user_id = v_user_id
              and status = 'pending'
              and expires_at > v_now
            order by created_at desc
            limit 1
            for update;

            if found then
                v_has_intent := true;
                v_code := v_intent.code;
                v_plan_id := v_intent.plan_id;
                v_expected_myr := v_intent.expected_myr;
            elsif v_currency = 'MYR' and p_amount is not null and p_amount >= 1.00 and p_amount < (14.99 - v_tolerance) then
                -- Unambiguously below the cheapest pass: safe to auto-credit as PAYG wallet-topup.
                v_plan_id := 'wallet-topup';
                v_expected_myr := 1.00;
            else
                -- Do not guess pass vs PAYG top-up for amounts >= pass-15 price without an active intent.
                v_plan_id := 'wallet-topup';
                v_expected_myr := 1.00;
                v_flag_reason := format(
                    'No active payment intent for %s (paid %s %s) — manual review required to grant pass or PAYG units',
                    v_email,
                    coalesce(nullif(v_currency, ''), 'UNKNOWN'),
                    coalesce(to_char(p_amount, 'FM999999990.00'), '?')
                );
                v_event_status := 'flagged_no_intent';
            end if;
        end if;
    end if;

    if v_user_id is null then
        insert into public.sociabuzz_webhook_events (
            external_id, event_status, amount_raw, currency, supporter_name,
            supporter_email, message, intent_code, raw_payload
        ) values (
            v_ext_id, 'unmatched', p_amount, v_currency, p_supporter_name,
            v_email, p_message, nullif(v_code, ''), p_raw_payload
        );
        return jsonb_build_object(
            'status', 'unmatched',
            'external_id', v_ext_id
        );
    end if;

    -- 3. Dedup against already-approved/converted manual payment_requests for the same reference.
    select * into v_existing_req
    from public.payment_requests
    where lower(trim(reference)) = lower(v_ext_id)
    for update;

    if found and v_existing_req.status in ('approved', 'converted') then
        if v_has_intent then
            update public.payment_intents
            set status = 'fulfilled', payment_request_id = v_existing_req.id
            where id = v_intent.id;
        end if;
        insert into public.sociabuzz_webhook_events (
            external_id, event_status, amount_raw, currency, supporter_name,
            supporter_email, message, intent_code, matched_user_id,
            payment_request_id, raw_payload
        ) values (
            v_ext_id, 'duplicate_already_approved', p_amount, v_currency,
            p_supporter_name, v_email, p_message, nullif(v_code, ''), v_user_id,
            v_existing_req.id, p_raw_payload
        );
        return jsonb_build_object(
            'status', 'duplicate_already_approved',
            'external_id', v_ext_id,
            'payment_request_id', v_existing_req.id
        );
    end if;

    -- 3b. Guard against double-crediting if a manual receipt for the exact same user & amount
    --     was already approved/converted in the last 2 hours under a different reference string.
    if v_flag_reason is null and p_amount is not null then
        select * into v_recent_manual
        from public.payment_requests
        where user_id = v_user_id
          and source = 'manual'
          and status in ('approved', 'converted')
          and abs(amount_myr - p_amount) <= 0.50
          and decided_at >= v_now - interval '2 hours'
        order by decided_at desc
        limit 1;

        if found then
            v_flag_reason := format(
                'Possible duplicate of recently approved manual receipt %s (MYR %s) — verify before approving',
                v_recent_manual.reference,
                to_char(v_recent_manual.amount_myr, 'FM999999990.00')
            );
            v_event_status := 'flagged_possible_duplicate';
        end if;
    end if;

    -- 4. Validate currency & amount.
    if v_flag_reason is null then
        if v_currency <> 'MYR' then
            v_flag_reason := format('Non-MYR payment (%s %s) for %s — manual review required', coalesce(p_amount::text, '?'), coalesce(nullif(v_currency, ''), 'UNKNOWN'), v_plan_id);
            v_event_status := 'flagged_currency';
        elsif v_plan_id = 'wallet-topup' then
            if p_amount is null or p_amount < 1.00 then
                v_flag_reason := format('PAYG top-up below RM 1.00: paid MYR %s — manual review required', coalesce(to_char(p_amount, 'FM999999990.00'), '0.00'));
                v_event_status := 'flagged_underpaid';
            end if;
        elsif p_amount is null or p_amount < (v_expected_myr - v_tolerance) then
            v_flag_reason := format(
                'Underpaid for %s: paid MYR %s (expected MYR %s, tolerance RM %s) — review or convert to PAYG',
                v_plan_id,
                coalesce(to_char(p_amount, 'FM999999990.00'), '0.00'),
                to_char(v_expected_myr, 'FM999999990.00'),
                to_char(v_tolerance, 'FM999999990.00')
            );
            v_event_status := 'flagged_underpaid';
        end if;
    end if;

    if v_flag_reason is not null then
        if v_existing_req.id is not null and v_existing_req.status = 'pending' then
            update public.payment_requests
            set note = left(v_flag_reason, 500),
                intent_code = coalesce(intent_code, nullif(v_code, ''))
            where id = v_existing_req.id
            returning * into v_req;
        else
            insert into public.payment_requests (
                user_id, plan_id, amount_myr, reference, note, receipt_path,
                status, source, intent_code
            ) values (
                v_user_id, v_plan_id, greatest(0, coalesce(p_amount, 0)), v_ext_id,
                left(v_flag_reason, 500), '', 'pending', 'sociabuzz_webhook', nullif(v_code, '')
            )
            returning * into v_req;
        end if;

        insert into public.sociabuzz_webhook_events (
            external_id, event_status, amount_raw, currency, supporter_name,
            supporter_email, message, intent_code, matched_user_id,
            payment_request_id, raw_payload
        ) values (
            v_ext_id, v_event_status, p_amount, v_currency, p_supporter_name,
            v_email, p_message, nullif(v_code, ''), v_user_id, v_req.id, p_raw_payload
        );

        return jsonb_build_object(
            'status', v_event_status,
            'external_id', v_ext_id,
            'payment_request_id', v_req.id,
            'reason', v_flag_reason
        );
    end if;

    -- 5. Valid payment! Lock user_credits and grant units/pass atomically.
    insert into public.user_credits (user_id, plan, balance, wallet_credit, last_reset_date, updated_at)
    values (v_user_id, 'free', v_free_daily, 0, v_today, v_now)
    on conflict (user_id) do nothing;

    select * into v_user
    from public.user_credits
    where user_id = v_user_id
    for update;

    if v_existing_req.id is null then
        select * into v_existing_req
        from public.payment_requests
        where user_id = v_user_id
          and status = 'pending'
          and plan_id = v_plan_id
          and created_at >= v_now - interval '6 hours'
        order by created_at desc
        limit 1
        for update;
    end if;

    if v_plan_id = 'wallet-topup' then
        v_gross_units := floor(p_amount * v_coin_quota_units)::bigint;
        v_debt_paid := least(v_user.debt_units, v_gross_units);
        v_net_units := v_gross_units - v_debt_paid;
        v_new_paid_until := v_user.paid_until;

        update public.user_credits
        set quota_wallet = quota_wallet + v_net_units,
            debt_units = debt_units - v_debt_paid,
            has_paid = true,
            updated_at = v_now
        where user_id = v_user_id;

        if v_existing_req.id is not null and v_existing_req.status = 'pending' then
            update public.payment_requests
            set status = 'approved',
                credit_granted = greatest(1, floor(p_amount)::bigint),
                decided_by = 'sociabuzz_webhook',
                decided_at = v_now,
                decision_note = format('Auto-approved PAYG top-up via SociaBuzz (%s, MYR %s -> +%s units)', v_ext_id, to_char(p_amount, 'FM999999990.00'), v_gross_units),
                intent_code = coalesce(intent_code, nullif(v_code, ''))
            where id = v_existing_req.id
            returning * into v_req;
        else
            insert into public.payment_requests (
                user_id, plan_id, amount_myr, reference, note, receipt_path,
                status, credit_granted, decided_by, decided_at, decision_note,
                source, intent_code
            ) values (
                v_user_id, 'wallet-topup', p_amount, v_ext_id,
                left(coalesce(nullif(trim(p_message), ''), 'SociaBuzz PAYG top-up'), 500),
                '', 'approved', greatest(1, floor(p_amount)::bigint), 'sociabuzz_webhook', v_now,
                format('Auto-approved PAYG top-up via SociaBuzz (MYR %s -> +%s units)', to_char(p_amount, 'FM999999990.00'), v_gross_units),
                'sociabuzz_webhook', nullif(v_code, '')
            )
            returning * into v_req;
        end if;

        insert into public.credit_ledger (
            user_id, kind, daily_delta, wallet_delta, coin_delta, unit_delta, reference, note
        )
        values (
            v_user_id,
            'payment_convert',
            0,
            0,
            0,
            v_gross_units,
            'sociabuzz:' || v_ext_id,
            case
                when v_debt_paid > 0 then format('Auto PAYG top-up via SociaBuzz (MYR %s): +%s units (%s debt settled, +%s wallet)', to_char(p_amount, 'FM999999990.00'), v_gross_units, v_debt_paid, v_net_units)
                else format('Auto PAYG top-up via SociaBuzz (MYR %s): +%s units', to_char(p_amount, 'FM999999990.00'), v_gross_units)
            end
        );
    else
        if v_plan_id = 'ultra-30' then
            v_days := 30;
            v_bundle_units := v_ultra_30_quota;
        elsif v_plan_id = 'pass-30' then
            v_days := 30;
            v_bundle_units := v_pass_30_quota;
        else
            v_plan_id := 'pass-15';
            v_days := 15;
            v_bundle_units := v_pass_15_quota;
        end if;

        v_is_active_pass := (v_user.ultra_until is not null and v_user.ultra_until > v_now)
            or (v_user.paid_until is not null and v_user.paid_until > v_now);
        v_current_remaining := case when v_is_active_pass then greatest(0, v_user.pass_quota_remaining) else 0 end;

        v_debt_paid := least(v_user.debt_units, v_bundle_units);
        v_net_units := v_bundle_units - v_debt_paid;

        if v_plan_id = 'ultra-30' then
            v_new_ultra_until := greatest(coalesce(v_user.ultra_until, v_now), v_now) + make_interval(days => v_days);
            v_new_paid_until := greatest(coalesce(v_user.paid_until, v_now), v_new_ultra_until);
            v_new_balance := greatest(v_user.balance, v_paid_daily * 10);

            update public.user_credits
            set plan = 'ultra',
                ultra_until = v_new_ultra_until,
                paid_until = v_new_paid_until,
                has_paid = true,
                pass_quota_remaining = v_current_remaining + v_net_units,
                pass_quota_total = v_current_remaining + v_bundle_units,
                debt_units = debt_units - v_debt_paid,
                balance = v_new_balance,
                last_reset_date = v_today,
                updated_at = v_now
            where user_id = v_user_id;
        else
            v_new_paid_until := greatest(coalesce(v_user.paid_until, v_now), v_now) + make_interval(days => v_days);
            v_new_balance := greatest(v_user.balance, v_paid_daily);

            update public.user_credits
            set plan = case when ultra_until is not null and ultra_until > v_now then 'ultra' else 'paid' end,
                paid_until = v_new_paid_until,
                has_paid = true,
                pass_quota_remaining = v_current_remaining + v_net_units,
                pass_quota_total = v_current_remaining + v_bundle_units,
                debt_units = debt_units - v_debt_paid,
                balance = v_new_balance,
                last_reset_date = v_today,
                updated_at = v_now
            where user_id = v_user_id;
        end if;

        if v_existing_req.id is not null and v_existing_req.status = 'pending' then
            update public.payment_requests
            set status = 'approved',
                credit_granted = 0,
                decided_by = 'sociabuzz_webhook',
                decided_at = v_now,
                decision_note = format('Auto-approved %s via SociaBuzz (%s, MYR %s, +%s units)', v_plan_id, v_ext_id, to_char(p_amount, 'FM999999990.00'), v_bundle_units),
                intent_code = coalesce(intent_code, nullif(v_code, ''))
            where id = v_existing_req.id
            returning * into v_req;
        else
            insert into public.payment_requests (
                user_id, plan_id, amount_myr, reference, note, receipt_path,
                status, credit_granted, decided_by, decided_at, decision_note,
                source, intent_code
            ) values (
                v_user_id, v_plan_id, p_amount, v_ext_id,
                left(coalesce(nullif(trim(p_message), ''), 'SociaBuzz auto-payment'), 500),
                '', 'approved', 0, 'sociabuzz_webhook', v_now,
                format('Auto-approved %s via SociaBuzz (MYR %s, +%s units)', v_plan_id, to_char(p_amount, 'FM999999990.00'), v_bundle_units),
                'sociabuzz_webhook', nullif(v_code, '')
            )
            returning * into v_req;
        end if;

        insert into public.credit_ledger (
            user_id, kind, daily_delta, wallet_delta, coin_delta, unit_delta, reference, note
        )
        values (
            v_user_id,
            'topup',
            v_new_balance - v_user.balance,
            0,
            0,
            v_bundle_units,
            'sociabuzz:' || v_ext_id,
            case
                when v_debt_paid > 0 then format('Auto-approved %s via SociaBuzz (+%s days, +%s units, %s debt settled)', v_plan_id, v_days, v_net_units, v_debt_paid)
                else format('Auto-approved %s via SociaBuzz (+%s days, +%s units)', v_plan_id, v_days, v_bundle_units)
            end
        );
    end if;

    if v_has_intent then
        update public.payment_intents
        set status = 'fulfilled',
            payment_request_id = v_req.id
        where id = v_intent.id;
    end if;

    insert into public.sociabuzz_webhook_events (
        external_id, event_status, amount_raw, currency, supporter_name,
        supporter_email, message, intent_code, matched_user_id,
        payment_request_id, raw_payload
    ) values (
        v_ext_id, 'auto_approved', p_amount, v_currency, p_supporter_name,
        v_email, p_message, nullif(v_code, ''), v_user_id, v_req.id, p_raw_payload
    );

    return jsonb_build_object(
        'status', 'auto_approved',
        'external_id', v_ext_id,
        'user_id', v_user_id,
        'plan_id', v_plan_id,
        'paid_until', v_new_paid_until,
        'units_granted', case when v_plan_id = 'wallet-topup' then v_gross_units else v_bundle_units end,
        'debt_settled', v_debt_paid,
        'payment_request_id', v_req.id
    );
end;
$function$;

revoke all on function public.process_sociabuzz_webhook(text, numeric, text, text, text, text, text, jsonb) from public, anon, authenticated;
grant execute on function public.process_sociabuzz_webhook(text, numeric, text, text, text, text, text, jsonb) to service_role;
