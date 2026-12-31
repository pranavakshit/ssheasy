import type { CSSProperties } from 'react';

interface SkeletonBoxProps {
  width?: number | string;
  height?: number | string;
  radius?: number | string;
  className?: string;
  style?: CSSProperties;
}

export function SkeletonBox({
  width = '100%',
  height = 14,
  radius = 6,
  className = '',
  style,
}: SkeletonBoxProps) {
  return (
    <span
      className={`skeleton-box ${className}`.trim()}
      aria-hidden="true"
      style={{
        width,
        height,
        borderRadius: radius,
        ...style,
      }}
    />
  );
}

export function SkeletonCard({
  lines = 3,
  height,
  className = '',
  style,
}: {
  lines?: number;
  height?: number | string;
  className?: string;
  style?: CSSProperties;
}) {
  return (
    <div
      className={`card skeleton-card ${className}`.trim()}
      aria-hidden="true"
      style={height ? { minHeight: height, ...style } : style}
    >
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
        <SkeletonBox width="42%" height={14} />
        <SkeletonBox width={54} height={20} radius={999} />
      </div>
      {Array.from({ length: lines }).map((_, idx) => (
        <SkeletonBox
          key={idx}
          width={idx === lines - 1 ? '62%' : idx % 2 === 0 ? '94%' : '82%'}
          height={12}
        />
      ))}
    </div>
  );
}

export function SkeletonRows({ count = 5, columns = 5 }: { count?: number; columns?: number }) {
  return (
    <>
      {Array.from({ length: count }).map((_, rowIdx) => (
        <tr key={rowIdx} aria-hidden="true">
          {Array.from({ length: columns }).map((__, colIdx) => (
            <td key={colIdx}>
              <SkeletonBox
                width={colIdx === 0 ? '72%' : colIdx === columns - 1 ? 68 : '58%'}
                height={13}
              />
            </td>
          ))}
        </tr>
      ))}
    </>
  );
}

export function SkeletonRegion({
  label,
  busy,
  className = '',
  children,
}: {
  label: string;
  busy: boolean;
  className?: string;
  children: React.ReactNode;
}) {
  return (
    <>
      <span className="sr-only" role="status" aria-live="polite">
        {busy ? label : ''}
      </span>
      <div className={className} aria-busy={busy ? 'true' : undefined}>
        {children}
      </div>
    </>
  );
}
