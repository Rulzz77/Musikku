-- MusikKu Community TTML storage for Supabase Free PostgreSQL.
-- Run once in Supabase Dashboard -> SQL Editor. Do not expose service_role to clients.

create table if not exists public.community_lyrics (
    track_id text primary key,
    title text not null,
    ttml text not null,
    sha256 text not null,
    added_at timestamptz not null default now(),
    constraint community_lyrics_track_id_length check (length(track_id) between 1 and 128),
    constraint community_lyrics_ttml_bytes check (octet_length(ttml) <= 1048576)
);

create table if not exists public.community_lyrics_pending (
    id text primary key,
    track_id text not null,
    title text not null,
    ttml text not null,
    sha256 text not null,
    submitted_at timestamptz not null default now(),
    constraint community_lyrics_pending_track_hash_unique unique (track_id, sha256),
    constraint community_lyrics_pending_ttml_bytes check (octet_length(ttml) <= 1048576)
);

create index if not exists community_lyrics_pending_submitted_at_idx
    on public.community_lyrics_pending (submitted_at desc);

create table if not exists public.community_lyrics_history (
    track_id text not null,
    title text not null,
    ttml text not null,
    sha256 text not null,
    added_at timestamptz not null,
    archived_at timestamptz not null default now(),
    primary key (track_id, sha256),
    constraint community_lyrics_history_ttml_bytes check (octet_length(ttml) <= 1048576)
);

alter table public.community_lyrics enable row level security;
alter table public.community_lyrics_pending enable row level security;
alter table public.community_lyrics_history enable row level security;

revoke all on public.community_lyrics from anon, authenticated;
revoke all on public.community_lyrics_pending from anon, authenticated;
revoke all on public.community_lyrics_history from anon, authenticated;
grant all on public.community_lyrics to service_role;
grant all on public.community_lyrics_pending to service_role;
grant all on public.community_lyrics_history to service_role;

create or replace function public.get_community_lyrics(p_track_id text)
returns jsonb
language sql
security definer
set search_path = public
as $$
    select jsonb_build_object(
        'trackId', c.track_id,
        'title', c.title,
        'ttml', c.ttml,
        'sha256', c.sha256,
        'addedAt', c.added_at
    )
    from public.community_lyrics c
    where c.track_id = p_track_id;
$$;

create or replace function public.submit_community_lyrics(
    p_track_id text,
    p_title text,
    p_ttml text,
    p_sha256 text,
    p_max_entries integer default 5000,
    p_max_pending integer default 200
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    current_doc public.community_lyrics%rowtype;
    pending_doc public.community_lyrics_pending%rowtype;
    pending_count integer;
    published_count integer;
    has_current boolean := false;
    stored_ttml_bytes bigint;
    new_id text;
    new_time timestamptz := now();
begin
    perform pg_advisory_xact_lock(hashtextextended(p_track_id, 0));

    select * into current_doc
    from public.community_lyrics
    where track_id = p_track_id;
    has_current := found;

    if has_current and current_doc.sha256 = p_sha256 then
        return jsonb_build_object('status', 'published');
    end if;

    select * into pending_doc
    from public.community_lyrics_pending
    where track_id = p_track_id and sha256 = p_sha256;

    if found then
        return jsonb_build_object(
            'status', 'pending_duplicate',
            'submission', jsonb_build_object(
                'id', pending_doc.id,
                'trackId', pending_doc.track_id,
                'title', pending_doc.title,
                'ttml', pending_doc.ttml,
                'sha256', pending_doc.sha256,
                'submittedAt', pending_doc.submitted_at
            )
        );
    end if;

    select count(*) into pending_count from public.community_lyrics_pending;
    if pending_count >= greatest(1, least(p_max_pending, 200)) then
        return jsonb_build_object('status', 'queue_full');
    end if;

    if not has_current then
        select count(*) into published_count from public.community_lyrics;
        if published_count >= greatest(1, least(p_max_entries, 5000)) then
            return jsonb_build_object('status', 'storage_full');
        end if;
    end if;

    select
        coalesce((select sum(octet_length(ttml)) from public.community_lyrics), 0) +
        coalesce((select sum(octet_length(ttml)) from public.community_lyrics_pending), 0) +
        coalesce((select sum(octet_length(ttml)) from public.community_lyrics_history), 0)
    into stored_ttml_bytes;

    -- Leave headroom under the Supabase Free database quota for row/index overhead.
    if stored_ttml_bytes + octet_length(p_ttml) > 350 * 1024 * 1024 then
        return jsonb_build_object('status', 'storage_full');
    end if;

    new_id := p_sha256;
    insert into public.community_lyrics_pending (
        id, track_id, title, ttml, sha256, submitted_at
    ) values (
        new_id, p_track_id, p_title, p_ttml, p_sha256, new_time
    );

    return jsonb_build_object(
        'status', 'pending',
        'submission', jsonb_build_object(
            'id', new_id,
            'trackId', p_track_id,
            'title', p_title,
            'ttml', p_ttml,
            'sha256', p_sha256,
            'submittedAt', new_time
        )
    );
end;
$$;

create or replace function public.list_pending_community_lyrics(p_limit integer default 10)
returns jsonb
language sql
security definer
set search_path = public
as $$
    select coalesce(
        jsonb_agg(
            jsonb_build_object(
                'id', items.id,
                'trackId', items.track_id,
                'title', items.title,
                'ttml', items.ttml,
                'sha256', items.sha256,
                'submittedAt', items.submitted_at
            ) order by items.submitted_at desc
        ),
        '[]'::jsonb
    )
    from (
        select *
        from public.community_lyrics_pending
        order by submitted_at desc
        limit greatest(1, least(coalesce(p_limit, 10), 20))
    ) items;
$$;

create or replace function public.approve_community_lyrics(p_track_id text, p_submission_id text)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    candidate public.community_lyrics_pending%rowtype;
    previous public.community_lyrics%rowtype;
    published_at timestamptz := now();
begin
    perform pg_advisory_xact_lock(hashtextextended(p_track_id, 0));

    select * into candidate
    from public.community_lyrics_pending
    where track_id = p_track_id and id = p_submission_id
    for update;

    if not found then
        return null;
    end if;

    select * into previous
    from public.community_lyrics
    where track_id = p_track_id
    for update;

    if found and previous.sha256 <> candidate.sha256 then
        insert into public.community_lyrics_history (
            track_id, title, ttml, sha256, added_at, archived_at
        ) values (
            previous.track_id, previous.title, previous.ttml,
            previous.sha256, previous.added_at, published_at
        )
        on conflict (track_id, sha256) do nothing;

        delete from public.community_lyrics_history
        where track_id = p_track_id
          and sha256 in (
              select sha256
              from public.community_lyrics_history
              where track_id = p_track_id
              order by archived_at desc
              offset 10
          );
    end if;

    insert into public.community_lyrics (track_id, title, ttml, sha256, added_at)
    values (candidate.track_id, candidate.title, candidate.ttml, candidate.sha256, published_at)
    on conflict (track_id) do update
    set title = excluded.title,
        ttml = excluded.ttml,
        sha256 = excluded.sha256,
        added_at = excluded.added_at;

    delete from public.community_lyrics_pending
    where track_id = p_track_id and id = p_submission_id;

    return jsonb_build_object(
        'trackId', candidate.track_id,
        'title', candidate.title,
        'ttml', candidate.ttml,
        'sha256', candidate.sha256,
        'addedAt', published_at
    );
end;
$$;

create or replace function public.reject_community_lyrics(p_track_id text, p_submission_id text)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    deleted_count integer;
begin
    delete from public.community_lyrics_pending
    where track_id = p_track_id and id = p_submission_id;
    get diagnostics deleted_count = row_count;
    return deleted_count > 0;
end;
$$;

revoke all on function public.get_community_lyrics(text) from public, anon, authenticated;
revoke all on function public.submit_community_lyrics(text, text, text, text, integer, integer) from public, anon, authenticated;
revoke all on function public.list_pending_community_lyrics(integer) from public, anon, authenticated;
revoke all on function public.approve_community_lyrics(text, text) from public, anon, authenticated;
revoke all on function public.reject_community_lyrics(text, text) from public, anon, authenticated;

grant execute on function public.get_community_lyrics(text) to service_role;
grant execute on function public.submit_community_lyrics(text, text, text, text, integer, integer) to service_role;
grant execute on function public.list_pending_community_lyrics(integer) to service_role;
grant execute on function public.approve_community_lyrics(text, text) to service_role;
grant execute on function public.reject_community_lyrics(text, text) to service_role;
