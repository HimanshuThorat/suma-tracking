# Step 48 - where everything lives (so you can change it later)

Each feature has its own files. Change only the file of the feature you are working on.

## 1. Roster (shift timetable) + Friday weekly import
| What | File |
|---|---|
| Database tables (never edit after it has run) | backend/src/main/resources/db/migration/V21__roster_journey_activity_offers.sql |
| Who is a Project Lead, publish, results (night shift, late) | backend/src/main/java/com/sumasoft/tracking/roster/RosterService.java |
| Reading the Excel file, cell text -> shift code, name matching | backend/src/main/java/com/sumasoft/tracking/roster/RosterImportService.java |
| API addresses | backend/src/main/java/com/sumasoft/tracking/roster/RosterController.java |
| Friday reminder (day and hour are settings roster.reminderDay / roster.reminderHour) | backend/src/main/java/com/sumasoft/tracking/roster/RosterScheduler.java |
| Excel download (same layout as the team sheet, can be imported back) | backend/src/main/java/com/sumasoft/tracking/roster/RosterExcelService.java |
| The page (Make roster, Fill shifts, Import Excel, Download) | frontend/src/pages/RosterPage.jsx |
| Look and colours of the page | frontend/src/styles/roster.css |
| Shift codes and colours | on the page: Roster > Plan roster > "+ Shift type" (table roster_shift_types) |

## 2. Shift Watch (who is really working) + activity report
| What | File |
|---|---|
| The 1-minute pulse from every open page | frontend/src/pulse.js |
| Live board, gaps, Excel report, minutes for offline / not active | backend/src/main/java/com/sumasoft/tracking/attendance/ShiftWatchService.java |
| API addresses | backend/src/main/java/com/sumasoft/tracking/attendance/ShiftWatchController.java |
| The screen (Attendance > Shift Watch) | frontend/src/pages/ShiftWatch.jsx and frontend/src/styles/shiftwatch.css |

## 3. People Journey (onboarding and offboarding)
| What | File |
|---|---|
| Rules: start exit, complete exit, rejoin, Excel export | backend/src/main/java/com/sumasoft/tracking/journey/JourneyService.java |
| API addresses | backend/src/main/java/com/sumasoft/tracking/journey/JourneyController.java |
| The page, and the checklist items (ONBOARD / OFFBOARD lists) | frontend/src/pages/JourneyPage.jsx |
| Look | frontend/src/styles/journey.css |
| Project history (from-to of every project) | filled automatically by the database trigger trg_assignment_period (V21) |

## 4. PCM > Offers & CTC
| What | File |
|---|---|
| CTC maths, income tax slabs (TAX_SLABS) | frontend/src/pages/PcmOffers.jsx |
| Saving structures and offers | backend/src/main/java/com/sumasoft/tracking/pcm/OfferService.java, OfferController.java |
| Look | frontend/src/styles/offers.css |

## Shared
- frontend/src/api.js: every API call (search "Step 48").
- backend/src/main/java/com/sumasoft/tracking/rbac/RouteRules.java: which permission each API address needs.
- backend/src/main/java/com/sumasoft/tracking/common/JsonSafe.java: turns database dates into plain text for the page.

## How to change something safely
1. Open the file from the table above in VS Code.
2. Change it, save (Ctrl + S).
3. Restart: powershell -ExecutionPolicy Bypass -File C:\Dev\SumaTracking\scripts\docker-start.ps1
4. A database change is always a NEW file V22__something.sql. Never edit V21 after it has run.
5. git add, git commit, git push.
