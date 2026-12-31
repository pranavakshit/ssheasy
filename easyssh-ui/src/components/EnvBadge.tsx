import { CUSTOM_TAG_SWATCHES, type CustomEnvTag, type EnvTag } from '../platform/types';

export function resolveCustomTagColor(tag: string, customTags?: CustomEnvTag[]): string | null {
  const lower = tag.trim().toLowerCase();
  const found = customTags?.find((t) => t.name.toLowerCase() === lower);
  if (!found) return null;
  const sw = CUSTOM_TAG_SWATCHES.find((s) => s.id === found.color);
  return sw ? sw.dark : '#A371F7';
}

export function EnvBadge({
  tag,
  customTags,
  showNone = false,
}: {
  tag: EnvTag;
  customTags?: CustomEnvTag[];
  showNone?: boolean;
}) {
  const lower = (tag || 'none').trim().toLowerCase();
  if (lower === 'none') {
    if (!showNone) return null;
    return <span className="badge badge-neutral">NONE</span>;
  }
  if (lower === 'prod') return <span className="badge badge-prod">PROD</span>;
  if (lower === 'staging') return <span className="badge badge-staging">STAGING</span>;
  if (lower === 'dev') return <span className="badge badge-dev">DEV</span>;
  const hex = resolveCustomTagColor(lower, customTags) ?? '#A371F7';
  return (
    <span
      className="badge"
      style={{
        background: `${hex}24`,
        color: hex,
        border: `1px solid ${hex}A6`,
      }}
    >
      {lower.toUpperCase()}
    </span>
  );
}
