-- ============================================================
-- Webcam Bridge — Supabase schema
-- Supabase SQL editor me ye poori file run kar dein.
-- ============================================================

-- 1) Devices table: har mobile phone ek row hai
create table if not exists public.devices (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users (id) on delete cascade,
  name text not null,                     -- "Office", "Home", "Shop"
  status text not null default 'offline', -- 'online' | 'offline' | 'in_use'
  in_use_by text,                         -- kaunsa PC/browser session use kar raha hai (optional)
  last_seen timestamptz default now(),
  created_at timestamptz default now()
);

-- Ek user ka same naam ka device dubara na bane
create unique index if not exists devices_user_name_unique
  on public.devices (user_id, name);

-- 2) Row Level Security: har user sirf apne devices dekh/badal sake
alter table public.devices enable row level security;

drop policy if exists "select own devices" on public.devices;
create policy "select own devices"
  on public.devices for select
  using (auth.uid() = user_id);

drop policy if exists "insert own devices" on public.devices;
create policy "insert own devices"
  on public.devices for insert
  with check (auth.uid() = user_id);

drop policy if exists "update own devices" on public.devices;
create policy "update own devices"
  on public.devices for update
  using (auth.uid() = user_id);

drop policy if exists "delete own devices" on public.devices;
create policy "delete own devices"
  on public.devices for delete
  using (auth.uid() = user_id);

-- 3) Realtime: devices table ke changes turant Chrome extension tak pahunchein
alter publication supabase_realtime add table public.devices;

-- 4) Purane "online" devices ko auto-offline karne ka helper
--    (agar phone crash ho jaye aur Stop na dab paaye, to 60s baad offline maan lo)
create or replace function public.mark_stale_devices_offline()
returns void language sql as $$
  update public.devices
  set status = 'offline', in_use_by = null
  where status in ('online','in_use')
    and last_seen < now() - interval '60 seconds';
$$;

-- Hint: isko har minute chalane ke liye Supabase Dashboard > Database > Cron
-- me ek job bana dein:  select public.mark_stale_devices_offline();
