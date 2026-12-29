package drt.client.components

import japgolly.scalajs.react.{ Callback, ReactMouseEventFromHtml }
import japgolly.scalajs.react.vdom.html_<^._
import org.scalajs.dom

private[components] object MainContent {
  private val id = "main-content"

  val target: TagMod = TagMod(^.id := id, ^.tabIndex := -1)

  def skipLink: VdomElement =
    <.a(
      ^.className := "govuk-skip-link",
      ^.href := s"#$id",
      ^.onClick ==> ((event: ReactMouseEventFromHtml) =>
        // The URL fragment is used by the SPA router; moving focus must not change it.
        event.preventDefaultCB >> Callback {
          dom.document.getElementById(id) match {
            case main: dom.html.Element =>
              main.focus()
            case _ => ()
          }
        }),
      "Skip to main content"
    )
}
