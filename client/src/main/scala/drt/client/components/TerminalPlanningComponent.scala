package drt.client.components

import diode.data.Pot
import diode.react.ReactConnectProxy
import drt.client.SPAMain.{ Loc, TerminalPageTabLoc, UrlDateParameter }
import drt.client.actions.Actions.GetForecast
import drt.client.components.DropInDialog.StringExtended
import drt.client.components.govuk.{
  Button,
  ButtonProps,
  RadioOption,
  Radios,
  RadiosProps,
  Select,
  SelectOption,
  SelectProps
}
import drt.client.modules.GoogleEventTracker
import drt.client.services.JSDateConversions.SDate
import drt.client.services.handlers.UpdateUserPreferences
import drt.client.services.{ DrtApi, SPACircuit }
import drt.shared.CrunchApi.{ ForecastPeriodWithHeadlines, ForecastTimeSlot, MillisSinceEpoch }
import drt.shared.Forecast
import io.kinoplan.scalajs.react.material.ui.core._
import io.kinoplan.scalajs.react.material.ui.core.system.SxProps
import japgolly.scalajs.react.component.Scala.Component
import japgolly.scalajs.react.extra.router.RouterCtl
import japgolly.scalajs.react.vdom.VdomElement
import japgolly.scalajs.react.vdom.html_<^._
import japgolly.scalajs.react.{ Callback, CtorType, ReactEvent, Reusability, ScalaComponent }
import org.scalajs.dom.{ document, Blob, HTMLAnchorElement, URL }
import uk.gov.homeoffice.drt.models.UserPreferences
import uk.gov.homeoffice.drt.ports.Terminals.Terminal
import uk.gov.homeoffice.drt.ports.{ AirportConfig, Queues }
import uk.gov.homeoffice.drt.time.{ MilliDate, SDateLike }

import scala.concurrent.ExecutionContext.Implicits.global
import scala.scalajs.js
import scala.scalajs.js.JSConverters.JSRichIterableOnce

object TerminalPlanningComponent {
  private case class TerminalPlanningModel(
      forecastPeriodPot: Pot[ForecastPeriodWithHeadlines],
      userPreferences: Pot[UserPreferences]
  )

  def getLastSunday(start: SDateLike): SDateLike = {
    val sunday = start.getLastSunday

    SDate(f"${sunday.getFullYear}-${sunday.getMonth}%02d-${sunday.getDate}%02dT00:00:00")
  }

  case class Props(page: TerminalPageTabLoc, router: RouterCtl[Loc], timePeriod: Int, airportConfig: AirportConfig)

  private val forecastWeeks: Seq[SDateLike] = (-4 to 30).map(w => getLastSunday(SDate.now()).addDays(w * 7))

  case class State(downloadingHeadlines: Boolean, downloadingStaff: Boolean, timePeriod: Int)

  implicit val propsReuse: Reusability[Props] = Reusability.always[Props]
  implicit val stateReuse: Reusability[State] =
    Reusability.by((s: State) => (s.downloadingHeadlines, s.downloadingStaff, s.timePeriod))

  private val modelRCP: ReactConnectProxy[TerminalPlanningModel] = SPACircuit.connect(model =>
    TerminalPlanningModel(forecastPeriodPot = model.forecastPeriodPot, userPreferences = model.userPreferences)
  )

  val component: Component[Props, State, Unit, CtorType.Props] = ScalaComponent.builder[Props]("TerminalForecast")
    .initialStateFromProps(p =>
      State(downloadingHeadlines = false, downloadingStaff = false, timePeriod = p.timePeriod)
    )
    .renderPS { (scope, props, state) =>
      modelRCP(modelProxy => {
        val model: TerminalPlanningModel = modelProxy()
        <.div(model.userPreferences.renderReady { userPreferences =>
          def handleWeekChange(value: String): Unit = {
            val selectedDate = SDate(value).toLocalDate.toISOString
            GoogleEventTracker.sendEvent(props.page.terminalName, "planning-select-week", selectedDate)
            props.router
              .set(props.page.withUrlParameters(UrlDateParameter(Option(selectedDate))))
              .runNow()
          }

          def downloadContent(content: String, filename: String): Unit = {
            val a = document.createElement("a").asInstanceOf[HTMLAnchorElement]
            a.setAttribute("href", URL.createObjectURL(new Blob(js.Array(content))))
            a.setAttribute("download", filename)
            a.click()
          }

          val headlineFiguresExportUrl =
            s"export/headlines/${defaultStartDate(props.page.dateFromUrlOrNow).millisSinceEpoch}/${props.page.terminal}"
          val staffRecommendationsExportUrl =
            s"export/planning/${defaultStartDate(props.page.dateFromUrlOrNow).millisSinceEpoch}/${props.page.terminal}"

          def createDownload(updateState: (State, Boolean) => State): String => Callback = url =>
            scope.modState(s => updateState(s, true)) >>
              Callback {
                val direct = scope.withEffectsImpure
                DrtApi.get(url)
                  .map { r =>
                    GoogleEventTracker.sendEvent(props.page.terminalName, "planning-export", url)
                    val fileName = r.getResponseHeader("Content-Disposition").split("filename=")(1)
                    downloadContent(r.responseText, fileName)
                    direct.modState(s => updateState(s, false))
                  }
                  .recover {
                    case _ => direct.modState(s => updateState(s, false))
                  }
              }

          <.div(
            MuiTypography(variant = "h2")(s"Planning"),
            MuiTypography(variant = "h3", sx = SxProps(Map("paddingTop" -> "0px")))("Headline Figures"),
            <.div(
              ^.className := "terminal-content-header",
              <.div(
                ^.className := "staffing-controls-wrapper",
                <.div(
                  ^.className := "staffing-controls-row hstack",
                  <.div(
                    ^.className := "staffing-controls-select",
                    Select(
                      SelectProps.withVisibleLabel(
                        name = "week-start-select",
                        id = "week-start-select",
                        options = forecastWeeks.map(week =>
                          SelectOption(week.toISOString, week.ddMMyyString)
                        ).toJSArray,
                        label = "Week start",
                        labelClassName = "govuk-label--s",
                        value = defaultStartDate(props.page.dateFromUrlOrNow).toISOString,
                        onChange = ((value: String) => handleWeekChange(value)): js.Function1[String, Unit],
                        className = "dynamic-width"
                      )
                    )
                  )
                ),
                MuiDivider()(),
                <.div(
                  ^.className := "staffing-controls-row",
                  buttonWithProgress(
                    "Export Headlines",
                    state.downloadingHeadlines,
                    createDownload((s: State, b: Boolean) => s.copy(downloadingHeadlines = b))(
                      headlineFiguresExportUrl
                    )
                  )
                )
              )
            ),
            model.forecastPeriodPot.renderReady { forecastPeriod =>
              <.table(
                ^.className := "headlines",
                ^.aria.label := "Daily pax breakdown",
                <.thead(
                  <.tr(
                    <.th(^.className := "queue-heading"),
                    forecastPeriod.headlines.queueDayHeadlines.map(_.day).toSet.toList.sorted.map(day =>
                      <.th(s"${SDate(MilliDate(day)).getDate}/${SDate(MilliDate(day)).getMonth}")
                    ).toTagMod
                  ), {
                    Queues.inOrder(forecastPeriod.headlines.queueDayHeadlines.map(_.queue).distinct).map { queue =>
                      <.tr(
                        <.th(^.className := "queue-heading", s"${Queues.displayName(queue)}"),
                        forecastPeriod.headlines.queueDayHeadlines.map(_.day).toSet.toList.sorted.map { day =>
                          val paxForQueueOnDay = forecastPeriod.headlines.queueDayHeadlines
                            .find(r => r.queue == queue && r.day == day).map(_.paxNos).getOrElse(0)
                          <.td(paxForQueueOnDay.toString)
                        }.toTagMod
                      )
                    }.toTagMod
                  }, {
                    val byDay = forecastPeriod.headlines.queueDayHeadlines.groupBy(_.day).toList
                    List(
                      <.tr(
                        ^.className := "total",
                        <.th(^.className := "queue-heading", "Total Pax"),
                        byDay.sortBy(_._1).map(hl => <.th(hl._2.map(_.paxNos).sum)).toTagMod
                      ),
                      <.tr(
                        ^.className := "total",
                        <.th(^.className := "queue-heading", "Workloads"),
                        byDay.sortBy(_._1).map(hl => <.th(hl._2.map(_.workload).sum)).toTagMod
                      )
                    ).toTagMod
                  }
                )
              )
            },
            MuiTypography(variant = "h3")("Available and recommended staff"),
            <.div(
              ^.className := "terminal-content-header vstack",
              <.div(
                ^.className := "staffing-controls-row planning-time-period-controls",
                Radios(RadiosProps(
                  name = "planning-time-period",
                  label = <.span("Time Period").rawNode,
                  legendSize = "s",
                  small = true,
                  inline = true,
                  value = state.timePeriod.toString,
                  onChange = ((value: String) => {
                    val daysInWeek = 7
                    val timePeriod = value.toInt
                    (scope.modState(_.copy(timePeriod = timePeriod)) >>
                      Callback(SPACircuit.dispatch(UpdateUserPreferences(
                        userPreferences.copy(userSelectedPlanningTimePeriod = timePeriod)
                      ))) >>
                      Callback(SPACircuit.dispatch(GetForecast(
                        props.page.dateFromUrlOrNow,
                        daysInWeek,
                        Terminal(props.page.terminalName),
                        timePeriod
                      ))) >>
                      Callback(GoogleEventTracker.sendEvent(
                        props.page.terminalName,
                        "planning-time-period",
                        value
                      ))).runNow()
                  }): js.Function1[String, Unit],
                  options = js.Array(
                    RadioOption("60", "Hourly").toJs,
                    RadioOption("15", "Every 15 minutes").toJs
                  )
                ))
              ),
              MuiDivider()(),
              <.div(
                ^.className := "staffing-controls-row",
                buttonWithProgress(
                  "Export Staff Requirements",
                  state.downloadingStaff,
                  createDownload((s: State, b: Boolean) => s.copy(downloadingStaff = b))(
                    staffRecommendationsExportUrl
                  )
                )
              )
            ),
            model.forecastPeriodPot.renderReady { forecastPeriod =>
              val sortedDays = forecastPeriod.forecast.days.toList.sortBy(_._1)
              val byTimeSlot: Seq[List[Option[ForecastTimeSlot]]] =
                Forecast.periodByTimeSlotAcrossDays(forecastPeriod.forecast)
              val slotStartTimes = Forecast.timeSlotStartTimes(
                forecastPeriod.forecast,
                (millis: MillisSinceEpoch) => SDate(millis).toHoursAndMinutes
              )

              <.table(
                ^.className := "forecast",
                ^.aria.label := "Daily staff breakdown",
                <.thead(
                  ^.className := "sticky-top",
                  <.tr(
                    <.th(^.className := "heading"),
                    sortedDays.map {
                      case (day, _) =>
                        <.th(
                          ^.colSpan := 2,
                          ^.className := "heading",
                          s"${SDate(MilliDate(day)).getDate}/${SDate(MilliDate(day)).getMonth}"
                        )
                    }.toTagMod
                  ),
                  <.tr(
                    <.th(^.className := "heading", "Time"),
                    sortedDays.flatMap(_ =>
                      List(<.th(^.className := "sub-heading", "Avail"), <.th(^.className := "sub-heading", "Rec"))
                    ).toTagMod
                  )
                ),
                <.tbody(
                  byTimeSlot.zip(slotStartTimes).map {
                    case (row, startTime) =>
                      <.tr(
                        <.td(s"$startTime"),
                        row.flatMap {
                          case Some(col) =>
                            val ragClass = TerminalDesksAndQueuesRow.ragStatus(col.required, col.available)
                            List(<.td(^.className := ragClass, col.available), <.td(col.required))
                          case None =>
                            List(<.td(), <.td())
                        }.toTagMod
                      )
                  }.toTagMod
                )
              )
            }
          )
        })
      })
    }
    .configure(Reusability.shouldComponentUpdate)
    .componentDidMount { p =>
      val daysInWeek = 7
      Callback(SPACircuit.dispatch(GetForecast(
        p.props.page.dateFromUrlOrNow,
        daysInWeek,
        Terminal(p.props.page.terminalName),
        p.props.timePeriod
      )))
    }
    .build

  private[components] def buttonWithProgress(label: String, isPreparing: Boolean, onDownload: Callback): VdomElement =
    Button(ButtonProps(
      children = <.span(
        ^.style := js.Dictionary("display" -> "inline-flex", "alignItems" -> "center", "gap" -> "15px"),
        if (isPreparing) MuiCircularProgress(size = "28px")() else EmptyVdom,
        if (isPreparing) "Preparing... please wait" else label
      ).rawNode,
      variant = "secondary",
      secondaryStyle = "home-office",
      disabled = isPreparing,
      onClick = ((_: ReactEvent) => onDownload.runNow()): js.Function1[ReactEvent, Unit]
    ))

  def defaultStartDate(date: SDateLike): SDateLike = getLastSunday(date)

  def apply(props: Props): VdomElement = component(props)
}
