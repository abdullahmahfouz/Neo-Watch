import { WarningCircle } from '@phosphor-icons/react'

export function LoadErrorNotice({ onRetry }) {
  return (
    <div className="pointer-events-auto mx-auto flex flex-wrap items-center gap-3 border border-[var(--color-amber)]/50 bg-[var(--color-panel)]/90 px-4 py-3 backdrop-blur-md">
      <WarningCircle size={16} className="shrink-0 text-[var(--color-amber)]" />
      <span className="text-xs text-[var(--color-bone)]">
        Asteroid data couldn&rsquo;t be loaded.
      </span>
      <button
        type="button"
        onClick={onRetry}
        className="min-h-9 border border-[var(--color-line-strong)] px-3 text-xs font-semibold text-[var(--color-bone)] transition-colors hover:border-[var(--color-amber)] hover:text-[var(--color-amber)]"
      >
        Try again
      </button>
    </div>
  )
}
