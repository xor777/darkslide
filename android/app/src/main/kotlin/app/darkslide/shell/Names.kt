package app.darkslide.shell

import app.darkslide.core.UI
import app.darkslide.films.FilmViews
import app.darkslide.films.Lenta
import app.darkslide.films.Thumbs
import app.darkslide.io.Io
import app.darkslide.ruler.Ruler
import app.darkslide.stage.Proba
import app.darkslide.stage.Stage
import app.darkslide.views.Views

/* The mockup's names: UI.edge.note(…), UI.sheets.open(…), UI.ruler.step(…) read here as they do there. */

val UI.layout: Layout get() = Page.layout
val UI.edge get() = Edge
val UI.panel get() = Panel
val UI.sheets get() = Sheets
val UI.pointers get() = Pointers
val UI.check get() = Check
val UI.perf get() = Perf
val UI.keys get() = Keys
val UI.debug get() = Debug
val UI.stage get() = Stage
val UI.proba get() = Proba
val UI.ruler get() = Ruler
val UI.lenta get() = Lenta
val UI.thumbs get() = Thumbs
val UI.filmviews get() = FilmViews
val UI.views get() = Views
val UI.io get() = Io
