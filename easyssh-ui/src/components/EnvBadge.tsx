import type { EnvTag } from '../platform/types';

export function EnvBadge({ tag }: { tag: EnvTag }) {
  const cls =
    tag === 'prod' ? 'badge badge-prod' : tag === 'staging' ? 'badge badge-staging' : 'badge badge-dev';
  return <span className={cls}>{tag.toUpperCase()}</span>;
}
