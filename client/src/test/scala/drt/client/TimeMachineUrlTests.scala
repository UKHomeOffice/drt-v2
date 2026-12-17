package drt.client

import drt.client.SPAMain.{ TerminalPageTabLoc, UrlTimeMachineDateParameter }
import org.scalajs.dom
import utest._

import java.time.Instant

object TimeMachineUrlTests extends TestSuite {
  private def withLhrPort(check: => Unit): Unit = {
    val port = dom.document.createElement("input")
    port.id = "port-code"
    port.setAttribute("value", "LHR")
    dom.document.body.appendChild(port)
    try check
    finally dom.document.body.removeChild(port)
  }

  private def arrivalsLink(timeMachineDate: String): TerminalPageTabLoc =
    TerminalPageTabLoc(
      terminalName = "T2",
      queryParams = Map("date" -> "2026-10-25", "tm-date" -> timeMachineDate)
    )

  val tests: Tests = Tests {
    test("Rewriting a Time Machine link preserves either occurrence of the repeated London hour") - withLhrPort {
      val examples = Seq(
        "2026-10-25T01:30+01:00" -> "2026-10-25T00:30:00Z",
        "2026-10-25T01:30+00:00" -> "2026-10-25T01:30:00Z"
      )

      examples.foreach { case (originalValue, utcValue) =>
        val original = arrivalsLink(originalValue)
        val updated = original.withUrlParameters(UrlTimeMachineDateParameter(original.maybeTimeMachineDate))
        val expectedMillis = Instant.parse(utcValue).toEpochMilli

        assert(original.viewMode.maybePointInTime.contains(expectedMillis))
        assert(updated.url.contains(s"tm-date=$utcValue"))
        assert(updated.viewMode.maybePointInTime.contains(expectedMillis))
        assert(updated.maybeViewDate == original.maybeViewDate)
      }
    }

    test("Legacy offset-free links still mean London time") - withLhrPort {
      val date = arrivalsLink("2026-10-25T01:30:00")
      assert(date.viewMode.maybePointInTime.contains(Instant.parse("2026-10-25T00:30:00Z").toEpochMilli))
    }

    test("Clearing Time Machine removes the URL parameter") - withLhrPort {
      val updated = arrivalsLink("2026-10-25T01:30:00Z").withUrlParameters(UrlTimeMachineDateParameter(None))
      assert(!updated.queryParams.contains("tm-date"))
      assert(updated.viewMode.maybePointInTime.isEmpty)
    }
  }
}
