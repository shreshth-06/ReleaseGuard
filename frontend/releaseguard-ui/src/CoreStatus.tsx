import { useQuery } from '@tanstack/react-query';

async function fetchReadiness(): Promise<boolean> {
  const response = await fetch('/health/core', { signal: AbortSignal.timeout(8000) });
  const body: unknown = await response.json();
  return response.ok && typeof body === 'object' && body !== null && 'status' in body && body.status === 'UP';
}

export function CoreStatus() {
  const { data, isPending, isError } = useQuery({
    queryKey: ['core-readiness'],
    queryFn: fetchReadiness,
    refetchInterval: 15_000,
    retry: false,
  });
  const [state, text] = isPending
    ? ['pending', 'Checking Core service…']
    : isError
      ? ['down', 'Core service is unreachable']
      : data
        ? ['up', 'Core service is ready']
        : ['down', 'Core service is not ready'];
  return (
    <span role="status" className={`core-status ${state}`}>
      <span aria-hidden="true" className="dot" />
      {text}
    </span>
  );
}
