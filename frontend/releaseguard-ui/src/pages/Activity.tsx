import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { api, type AuditEvent, type Paged } from '../api';
import { canWrite, useSession, useTime } from '../session';
import { Failure, label, Loading, Pages } from '../ui';

const show = (value: unknown) => (value === null || value === undefined || value === '' ? 'empty' : typeof value === 'string' ? value : JSON.stringify(value));

function changes({ before, after }: AuditEvent) {
  if (!before || !after) return [];
  return Object.keys(after)
    .filter((key) => key !== 'contentHash' && JSON.stringify(before[key]) !== JSON.stringify(after[key]))
    .map((key) => `${key}: ${show(before[key])} → ${show(after[key])}`);
}

export function Activity({ filter = '' }: { filter?: string }) {
  const { me } = useSession();
  const time = useTime();
  const [page, setPage] = useState(0);
  const { data, error, refetch } = useQuery({
    queryKey: ['audit', filter, page],
    queryFn: () => api<Paged<AuditEvent>>(`/audit-events?size=10&page=${page}${filter && `&${filter}`}`),
    enabled: canWrite(me.role),
  });
  if (!canWrite(me.role)) return null;
  return (
    <section className="card pad">
      <h2>Activity</h2>
      {error ? (
        <Failure error={error} retry={() => void refetch()} />
      ) : !data ? (
        <Loading />
      ) : data.items.length === 0 ? (
        <p>Nothing has been recorded yet.</p>
      ) : (
        <>
          <ul className="activity">
            {data.items.map((event) => (
              <li key={event.id}>
                <strong>{label(event.action)}</strong> by {event.actor} <span className="small">{time(event.createdAt)}</span>
                {changes(event).map((line) => (
                  <div key={line} className="small wrap">
                    {line}
                  </div>
                ))}
              </li>
            ))}
          </ul>
          <Pages of="activity" data={data} go={setPage} />
        </>
      )}
    </section>
  );
}
