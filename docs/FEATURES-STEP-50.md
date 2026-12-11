# Step 50 - Employee Lifecycle (onboarding and offboarding) and profile photos

## Who can use it
| What | Who |
|---|---|
| Open Employee Lifecycle, add employees, fill details, checklists, assets, start an exit | Super Admin, and roles given "Employee lifecycle" (EMPLOYEE_LIFECYCLE) |
| Salary, bank, documents, final settlement | Super Admin, and roles given EMPLOYEE_SENSITIVE |
| Change an Employee ID or a Suma Tracking role, approve access, approve an exit, put someone on a project from here | Super Admin only |
| Own profile photo (Settings > My account) | Everybody |

## Rules
- A new employee (from Employee Lifecycle or from Team Management) starts in ONBOARDING.
  They cannot sign in and cannot be put on any project until "Complete onboarding" is pressed.
- Every Employee ID and every login email is unique (the database refuses a copy).
- Bank account numbers are encrypted (AES-256) with the key in private-data\data-key.txt. Back that file up.
- Salary amounts are never written to the activity log. Showing a full account number is logged.
- Nothing is deleted: removed documents are hidden, exits are kept as Completed or Cancelled.
- Access removal: on the last working date after approval (automatic, every 30 minutes), or at once with "Remove access now".
  It closes sessions, blocks trusted devices, ends project assignments and makes the account inactive.
  Internal transfer only closes sessions.

## Where things are
| What | File |
|---|---|
| Tables, permissions | backend/src/main/resources/db/migration/V22__employee_lifecycle_and_photos.sql |
| All rules | backend/src/main/java/com/sumasoft/tracking/elm/ElmService.java |
| API addresses | backend/src/main/java/com/sumasoft/tracking/elm/ElmController.java |
| Automatic access removal | backend/src/main/java/com/sumasoft/tracking/elm/ElmScheduler.java |
| Encryption | backend/src/main/java/com/sumasoft/tracking/common/DataCrypto.java |
| Profile photos | backend/src/main/java/com/sumasoft/tracking/photo/PhotoService.java, PhotoController.java; frontend/src/photo.jsx |
| The page, checklist items (ONBOARD, OFFBOARD) | frontend/src/pages/ElmPage.jsx |
| Look | frontend/src/styles/elm.css |
| Data key | scripts/docker-common.ps1 (Set-DataKey), scripts/start-backend.ps1, docker-compose.yml |

People Journey no longer has Onboarding and Exit tabs; it shows the story and projects only.
