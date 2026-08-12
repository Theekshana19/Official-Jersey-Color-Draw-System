/**
 * Draw and batch lifecycle, mirroring the Java domain core in `backend/` and
 * docs/00-domain-model.md §3–4. When the real API arrives these types stay; only the
 * implementation behind `DrawService` changes.
 */

/** Administrative decision made before the lock. Decides who is in the allocation. */
export type ParticipationStatus = 'ELIGIBLE' | 'WITHDRAWN' | 'DISQUALIFIED';

/**
 * Live fact about whether a leader can drive their own reveal right now.
 *
 * Never merged with {@link ParticipationStatus} and never derived from it. An eligible batch that
 * is `ABSENT` still receives a colour.
 */
export type AttendanceStatus = 'READY' | 'NOT_READY' | 'ABSENT';

export type DrawStatus =
  | 'DRAFT'
  | 'READY_FOR_DRAW'
  | 'LOCKED'
  | 'LIVE'
  | 'COMPLETED'
  | 'CANCELLED';

/** Per-batch reveal progress. `REVEALING` is what lets the projector mirror a spin in flight. */
export type RevealState = 'UNREVEALED' | 'REVEALING' | 'REVEALED';

export type RevealMethod = 'LIVE_SPIN' | 'ADMIN_ON_BEHALF' | 'AUTO_REVEAL';

/** Which category round a batch draws in. Stored per batch — never derived from year in code. */
export type DrawCategory = 'SENIOR' | 'JUNIOR';

export type EventStatus =
  | 'SETUP'
  | 'SENIOR_LOCKED'
  | 'SENIOR_LIVE'
  | 'SENIOR_COMPLETED'
  | 'JUNIOR_LOCKED'
  | 'JUNIOR_LIVE'
  | 'COMPLETED';

export const DRAW_CATEGORY_LABELS: Record<DrawCategory, string> = {
  SENIOR: 'Senior',
  JUNIOR: 'Junior',
};

export const EVENT_STATUS_LABELS: Record<EventStatus, string> = {
  SETUP: 'Setup',
  SENIOR_LOCKED: 'Senior locked',
  SENIOR_LIVE: 'Senior live',
  SENIOR_COMPLETED: 'Senior complete',
  JUNIOR_LOCKED: 'Junior locked',
  JUNIOR_LIVE: 'Junior live',
  COMPLETED: 'Complete',
};

export const DRAW_STATUS_LABELS: Record<DrawStatus, string> = {
  DRAFT: 'Draft',
  READY_FOR_DRAW: 'Ready',
  LOCKED: 'Locked',
  LIVE: 'Live',
  COMPLETED: 'Completed',
  CANCELLED: 'Cancelled',
};

export const ATTENDANCE_LABELS: Record<AttendanceStatus, string> = {
  READY: 'Ready',
  NOT_READY: 'Not ready',
  ABSENT: 'Absent',
};

export const PARTICIPATION_LABELS: Record<ParticipationStatus, string> = {
  ELIGIBLE: 'Eligible',
  WITHDRAWN: 'Withdrawn',
  DISQUALIFIED: 'Disqualified',
};

export const REVEAL_METHOD_LABELS: Record<RevealMethod, string> = {
  LIVE_SPIN: 'Live spin',
  ADMIN_ON_BEHALF: 'Revealed on behalf',
  AUTO_REVEAL: 'Auto revealed',
};

export function drawHasAllocations(status: DrawStatus): boolean {
  return status === 'LOCKED' || status === 'LIVE' || status === 'COMPLETED';
}

export function drawIsTerminal(status: DrawStatus): boolean {
  return status === 'COMPLETED' || status === 'CANCELLED';
}

/** Whether a team's own device may trigger its reveal. Admins are not bound by this. */
export function canSelfReveal(attendance: AttendanceStatus): boolean {
  return attendance === 'READY';
}

export function entersAllocation(participation: ParticipationStatus): boolean {
  return participation === 'ELIGIBLE';
}
