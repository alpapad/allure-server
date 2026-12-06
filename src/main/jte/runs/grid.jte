@import java.util.List
@import java.util.Map
@import ru.iopump.qa.allure.web.RunRow
@import ru.iopump.qa.allure.web.dto.CurrentUserView
@param List<RunRow> rows
@param Map<String, String> flash = null
@param CurrentUserView currentUser = null
!{ var canMutate = currentUser != null && currentUser.authenticated(); }
<div id="runs-grid" hx-get="/app/runs/grid" hx-trigger="every 5s" hx-swap="outerHTML">
  @template.partials.flash(flash = flash)
  <table class="min-w-full text-sm">
    <thead class="bg-surface text-left text-xs uppercase tracking-wide text-text-muted">
      <tr>
        <th scope="col" class="px-3 py-2">Path</th>
        <th scope="col" class="px-3 py-2">External id</th>
        <th scope="col" class="px-3 py-2">Status</th>
        <th scope="col" class="px-3 py-2 text-right">Results</th>
        <th scope="col" class="px-3 py-2 text-center">Batches</th>
        <th scope="col" class="px-3 py-2">Updated (UTC)</th>
        <th scope="col" class="px-3 py-2">Links</th>
        <th scope="col" class="px-3 py-2 text-center">Actions</th>
      </tr>
    </thead>
    <tbody class="divide-y divide-border-subtle">
      @if(rows.isEmpty())
        <tr>
          <td colspan="8" class="px-3 py-6 text-center text-sm text-text-muted">No runs.</td>
        </tr>
      @else
        @for(RunRow r : rows)
          <tr class="hover:bg-surface/60 transition-colors" data-run-id="${r.id()}">
            <td class="px-3 py-3 font-medium text-text break-words">${r.path()}</td>
            <td class="px-3 py-3 font-mono text-xs text-text-muted break-all">${r.externalId()}</td>
            <td class="px-3 py-3 text-text">${r.status()}</td>
            <td class="px-3 py-3 text-right tabular-nums">${r.results()}</td>
            <td class="px-3 py-3 text-center tabular-nums">${r.batches()}</td>
            <td class="px-3 py-3 whitespace-nowrap tabular-nums text-text-muted">${r.updated()}</td>
            <td class="px-3 py-3 whitespace-nowrap">
              @if(!r.liveUrl().isEmpty())
                <a href="${r.liveUrl()}" target="_blank" rel="noopener" class="text-primary hover:underline">live ↗</a>
              @endif
              @if(!r.reportUrl().isEmpty())
                <a href="${r.reportUrl()}" target="_blank" rel="noopener" class="text-primary hover:underline">report ↗</a>
              @endif
            </td>
            <td class="px-3 py-3 text-center whitespace-nowrap">
              @if(canMutate && r.canComplete())
                <button type="button"
                        hx-post="/app/runs/${r.id()}/complete"
                        hx-target="#runs-grid"
                        hx-swap="outerHTML"
                        hx-confirm="Complete this run and make the final report?"
                        class="rounded-md px-2 py-1 text-xs text-primary hover:bg-surface">Complete</button>
              @endif
              @if(canMutate && r.canAbort())
                <button type="button"
                        hx-post="/app/runs/${r.id()}/abort"
                        hx-target="#runs-grid"
                        hx-swap="outerHTML"
                        hx-confirm="Abort this run? The result files are deleted."
                        class="rounded-md px-2 py-1 text-xs text-error hover:bg-error/10">Abort</button>
              @endif
            </td>
          </tr>
        @endfor
      @endif
    </tbody>
  </table>
</div>
