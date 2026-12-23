# Car records

One `.txt` file per real car, made in the app with **Tools → Adapter check, car record → Share car record**.
Each file holds what the car answered to read-only requests. The last 6 characters of the VIN are left out.

`CarRecordTest.recordsOfRealCars` replays every file here as a simulated car and checks that the scan still
finds the same modules. After adding a file, add the car to [docs/coverage.md](../../docs/coverage.md).

There are no records yet. Do not add records made with the demo cars.
