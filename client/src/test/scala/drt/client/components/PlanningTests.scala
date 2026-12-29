package drt.client.components

import drt.client.SPAMain.{ Loc, TerminalPageTabLoc }
import drt.client.actions.Actions.SetForecastPeriod
import drt.client.services.JSDateConversions._
import drt.client.services.SPACircuit
import drt.client.services.handlers.SetUserPreferences
import drt.shared.CrunchApi.{ ForecastHeadlineFigures, ForecastPeriod, ForecastPeriodWithHeadlines }
import japgolly.scalajs.react.ReactDOM
import japgolly.scalajs.react.test.{ MockRouterCtl, Simulate }
import org.scalajs.dom
import uk.gov.homeoffice.drt.models.UserPreferences
import utest.{ TestSuite, _ }

import scala.scalajs.js

object PlanningTests extends TestSuite {

  import TerminalPlanningComponent.getLastSunday

  def tests: Tests = Tests {
    test("time period radios retain focus while the forecast refreshes") {
      val container = dom.document.createElement("div")
      val inputs = Seq("port-code" -> "LHR", "ga-code" -> "", "csrfToken" -> "test").map { case (id, value) =>
        val input = dom.document.createElement("input")
        input.id = id
        input.setAttribute("value", value)
        dom.document.body.appendChild(input)
        input
      }
      dom.document.body.appendChild(container)
      val global = js.Dynamic.global.globalThis
      val previousXhr = global.selectDynamic("XMLHttpRequest")
      val xhr = dom.window.asInstanceOf[js.Dynamic].XMLHttpRequest
      val previousSend = xhr.prototype.send
      global.updateDynamic("XMLHttpRequest")(xhr)
      xhr.prototype.send = ((_: js.Any) => ()): js.Function1[js.Any, Unit]

      try {
        val preferences = UserPreferences(
          userSelectedPlanningTimePeriod = 60,
          hidePaxDataSourceDescription = false,
          showStaffingShiftView = false,
          desksAndQueuesIntervalMinutes = 15,
          portDashboardIntervalMinutes = Map.empty,
          portDashboardTerminals = Map.empty
        )
        SPACircuit.dispatch(SetUserPreferences(preferences))
        val page = TerminalPageTabLoc("T2", modeStr = "planning", queryParams = Map("date" -> "2026-12-27"))
        TerminalPlanningComponent(TerminalPlanningComponent.Props(page, MockRouterCtl[Loc](), 60, page.portConfig))
          .renderIntoDOM(container)
        val forecast = ForecastPeriodWithHeadlines(
          ForecastPeriod(60, Map.empty),
          ForecastHeadlineFigures(Seq.empty)
        )
        SPACircuit.dispatch(SetForecastPeriod(Some(forecast)))

        val quarterly = container.querySelector("input[value='15']").asInstanceOf[dom.html.Input]
        assert(quarterly != null)
        assert(container.querySelector(".govuk-fieldset__legend").textContent == "Time Period")
        assert(container.querySelector(".forecast") != null)
        quarterly.focus()
        Simulate.keyDown(quarterly, js.Dynamic.literal("key" -> "ArrowRight"))
        Simulate.change(quarterly)

        assert(quarterly.checked)
        assert(dom.document.activeElement == quarterly)
        assert(container.querySelector("input[value='15']") == quarterly)
        assert(container.querySelector(".forecast") == null)
        assert(container.textContent.contains("Export Staff Requirements"))

        SPACircuit.dispatch(SetForecastPeriod(Some(forecast.copy(forecast = ForecastPeriod(15, Map.empty)))))
        SPACircuit.dispatch(SetUserPreferences(preferences.copy(userSelectedPlanningTimePeriod = 15)))
        assert(container.querySelector(".forecast") != null)
        assert(container.querySelector("input[value='15']") == quarterly)
        assert(quarterly.checked)
        assert(dom.document.activeElement == quarterly)

        SPACircuit.dispatch(SetForecastPeriod(None))
        assert(container.querySelector("input[value='15']") == quarterly)
        assert(dom.document.activeElement == quarterly)
      } finally {
        ReactDOM.unmountComponentAtNode(container)
        global.updateDynamic("XMLHttpRequest")(previousXhr)
        xhr.prototype.send = previousSend
        dom.document.body.removeChild(container)
        inputs.foreach(dom.document.body.removeChild)
      }
    }

    test("When getting the previous Sunday for a date") {
      test("Given a Sunday then I should get Midnight same day back") {
        val start = SDate("2017-10-22T18:15:00")

        val result = getLastSunday(start)

        val expected = SDate("2017-10-22T00:00:00")

        assert(result.toISOString == expected.toISOString)
      }
      test("Given a Monday then I should get Midnight previous Sunday back") {
        val start = SDate("2017-10-23T18:15:00")

        val result = getLastSunday(start)

        val expected = SDate("2017-10-22T00:00:00")

        assert(result.toISOString == expected.toISOString)
      }
      test("Given a Friday then I should get Midnight last Sunday back") {
        val start = SDate("2017-10-27T18:15:00")

        val result = getLastSunday(start)

        val expected = SDate("2017-10-22T00:00:00")

        assert(result.toISOString == expected.toISOString)
      }
      test("Given a Saturday then I should get Midnight last Sunday back") {
        val start = SDate("2017-10-28T18:15:00")

        val result = getLastSunday(start)

        val expected = SDate("2017-10-22T00:00:00")

        assert(result.toISOString == expected.toISOString)
      }
    }
  }
}
