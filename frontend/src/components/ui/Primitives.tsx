import type { ReactNode } from 'react';
import type {
  AttendanceStatus,
  DrawStatus,
  ParticipationStatus,
  RevealState,
} from '@/domain/draw';
import { ATTENDANCE_LABELS, DRAW_STATUS_LABELS, PARTICIPATION_LABELS } from '@/domain/draw';

export function Panel({
  title,
  action,
  children,
  tone = 'default',
}: {
  title?: string;
  action?: ReactNode;
  children: ReactNode;
  tone?: 'default' | 'warning' | 'sealed';
}) {
  return (
    <section className={`panel panel--${tone}`}>
      {(title || action) && (
        <header className="panel__head">
          {title && <h2 className="panel__title">{title}</h2>}
          {action}
        </header>
      )}
      {children}
    </section>
  );
}

export function StatTile({
  label,
  value,
  tone = 'default',
  hint,
}: {
  label: string;
  value: ReactNode;
  tone?: 'default' | 'gold' | 'ready' | 'waiting' | 'absent';
  hint?: string;
}) {
  return (
    <div className={`stat stat--${tone}`}>
      <span className="stat__label">{label}</span>
      <span className="stat__value">{value}</span>
      {hint && <span className="stat__hint">{hint}</span>}
    </div>
  );
}

export function StatGrid({ children }: { children: ReactNode }) {
  return <div className="stat-grid">{children}</div>;
}

export function DrawStatusPill({ status }: { status: DrawStatus }) {
  return <span className={`pill pill--draw-${status.toLowerCase()}`}>{DRAW_STATUS_LABELS[status]}</span>;
}

export function AttendancePill({ status }: { status: AttendanceStatus }) {
  const dot = status === 'READY' ? '●' : status === 'NOT_READY' ? '●' : '●';
  return (
    <span className={`pill pill--attendance-${status.toLowerCase()}`}>
      <span aria-hidden>{dot}</span> {ATTENDANCE_LABELS[status]}
    </span>
  );
}

export function ParticipationPill({ status }: { status: ParticipationStatus }) {
  return (
    <span className={`pill pill--participation-${status.toLowerCase()}`}>
      {PARTICIPATION_LABELS[status]}
    </span>
  );
}

export function RevealPill({ state }: { state: RevealState }) {
  const label =
    state === 'REVEALED' ? 'Revealed' : state === 'REVEALING' ? 'Revealing…' : 'Sealed';
  return <span className={`pill pill--reveal-${state.toLowerCase()}`}>{label}</span>;
}

export function BatchBadge({
  initials,
  size = 'md',
}: {
  initials: string;
  size?: 'sm' | 'md' | 'lg';
}) {
  return (
    <span className={`badge badge--${size}`} aria-hidden>
      {initials}
    </span>
  );
}

export function Masthead({
  caption,
  compact = false,
}: {
  caption?: string;
  compact?: boolean;
}) {
  return (
    <div className={`masthead ${compact ? 'masthead--compact' : ''}`}>
      <span className="masthead__rcc">
        RCC<span className="masthead__legends">LEGENDS</span>
      </span>
      <span className="masthead__league">CRICKET LEAGUE 2026</span>
      {caption && <p className="masthead__caption">{caption}</p>}
    </div>
  );
}

export function ErrorNote({ message }: { message: string | null }) {
  if (!message) return null;
  return (
    <p className="error-note" role="alert">
      {message}
    </p>
  );
}

export function EmptyNote({ children }: { children: ReactNode }) {
  return <p className="panel__note">{children}</p>;
}
