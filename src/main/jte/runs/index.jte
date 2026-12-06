@import java.util.List
@import java.util.Map
@import org.springframework.security.web.csrf.CsrfToken
@import ru.iopump.qa.allure.web.RunRow
@import ru.iopump.qa.allure.web.dto.CurrentUserView
@param List<RunRow> rows
@param Map<String, String> flash = null
@param CurrentUserView currentUser = null
@param boolean authEnabled = false
@param boolean isAdmin = false
@param boolean signInRequired = false
@param CsrfToken csrf = null
@template.layout.main(
    title = "Runs",
    activeNav = "runs",
    currentUser = currentUser,
    authEnabled = authEnabled,
    isAdmin = isAdmin,
    signInRequired = signInRequired,
    csrf = csrf,
    content = @`
      <section class="space-y-6">
        <h1 class="text-xl font-semibold text-text">Runs</h1>
        <div class="card overflow-x-auto">
          @template.runs.grid(rows = rows, flash = flash, currentUser = currentUser)
        </div>
      </section>
    `)
