package drt.client.components

import japgolly.scalajs.react.ReactDOM
import japgolly.scalajs.react.vdom.html_<^._
import org.scalajs.dom
import utest._

object MainContentTest extends TestSuite {
  def tests: Tests = Tests {
    test("skip link moves focus to the landmark without changing the route") {
      val container = dom.document.createElement("div")
      dom.document.body.appendChild(container)
      val previousUrl = dom.window.location.href
      val route = "#terminal/T1/current/arrivals/?date=2026-12-29"
      dom.window.history.replaceState(null, "", route)

      try {
        <.div(
          MainContent.skipLink,
          <.a(^.href := "#trainingHub/dropInBooking", "Training Hub"),
          <.main(MainContent.target, <.h2("Queues & Arrivals"), <.button("Export"))
        ).renderIntoDOM(container)

        val main = container.querySelector("main")
        val skipLink = container.querySelector(".govuk-skip-link").asInstanceOf[dom.html.Anchor]
        assert(skipLink.textContent == "Skip to main content")
        assert(skipLink.getAttribute("href") == s"#${main.id}")
        skipLink.focus()
        skipLink.click()

        assert(dom.document.activeElement == main)
        assert(dom.window.location.hash == route)
      } finally {
        ReactDOM.unmountComponentAtNode(container)
        container.remove()
        dom.window.history.replaceState(null, "", previousUrl)
      }
    }
  }
}
