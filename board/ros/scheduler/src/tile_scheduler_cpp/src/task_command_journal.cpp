#include "tile_scheduler_cpp/task_command_journal.hpp"

#include <boost/filesystem.hpp>
#include <sqlite3.h>

#include <memory>
#include <utility>

namespace tile_scheduler_cpp {
namespace {
using Statement = std::unique_ptr<sqlite3_stmt, decltype(&sqlite3_finalize)>;

Statement query(sqlite3* database, const char* sql) {
  sqlite3_stmt* statement = nullptr;
  sqlite3_prepare_v2(database, sql, -1, &statement, nullptr);
  return Statement(statement, sqlite3_finalize);
}

bool bind(sqlite3_stmt* statement, int index, const std::string& value) {
  return sqlite3_bind_text(statement, index, value.data(), value.size(), SQLITE_TRANSIENT) == SQLITE_OK;
}

std::string field(sqlite3_stmt* statement, int index) {
  const auto* value = sqlite3_column_text(statement, index);
  return value ? std::string(reinterpret_cast<const char*>(value),
                             sqlite3_column_bytes(statement, index)) : std::string{};
}
}  // namespace

TaskCommandJournal::TaskCommandJournal(std::string directory) : directory_(std::move(directory)) {}

TaskCommandJournal::~TaskCommandJournal() {
  if (database_) sqlite3_close(database_);
}

bool TaskCommandJournal::open() {
  if (database_) return true;
  boost::system::error_code error;
  boost::filesystem::create_directories(directory_, error);
  if (error) return false;
  sqlite3* database = nullptr;
  const auto file = directory_ + "/mqtt_task_commands.sqlite3";
  if (sqlite3_open_v2(file.c_str(), &database, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE, nullptr) == SQLITE_OK &&
      sqlite3_busy_timeout(database, 250) == SQLITE_OK &&
      sqlite3_exec(database,
          "PRAGMA synchronous=FULL;"
          "CREATE TABLE IF NOT EXISTS commands ("
          "device TEXT NOT NULL, request TEXT NOT NULL, action TEXT NOT NULL, "
          "project TEXT NOT NULL, task TEXT NOT NULL, reply TEXT, "
          "PRIMARY KEY(device, request));", nullptr, nullptr, nullptr) == SQLITE_OK) {
    database_ = database;
    return true;
  }
  if (database) sqlite3_close(database);
  return false;
}

TaskCommandJournal::Decision TaskCommandJournal::claim(
    const std::string& device, const std::string& request, const std::string& action,
    const std::string& project, const std::string& task, std::string& reply) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!open()) return Decision::Unavailable;
  {
    // A committed claim precedes any scheduler side effect. A crash before
    // completion leaves an indeterminate request which must never be replayed.
    auto insert = query(database_,
        "INSERT OR IGNORE INTO commands(device,request,action,project,task) VALUES(?,?,?,?,?)");
    if (!insert || !bind(insert.get(), 1, device) || !bind(insert.get(), 2, request) ||
        !bind(insert.get(), 3, action) || !bind(insert.get(), 4, project) ||
        !bind(insert.get(), 5, task) || sqlite3_step(insert.get()) != SQLITE_DONE) {
      return Decision::Unavailable;
    }
    if (sqlite3_changes(database_) == 1) return Decision::Execute;
  }
  auto select = query(database_, "SELECT action,project,task,reply FROM commands WHERE device=? AND request=?");
  if (!select || !bind(select.get(), 1, device) || !bind(select.get(), 2, request) ||
      sqlite3_step(select.get()) != SQLITE_ROW) return Decision::Unavailable;
  if (field(select.get(), 0) != action || field(select.get(), 1) != project ||
      field(select.get(), 2) != task) return Decision::Conflict;
  if (sqlite3_column_type(select.get(), 3) == SQLITE_NULL) return Decision::Pending;
  reply = field(select.get(), 3);
  return Decision::Replay;
}

bool TaskCommandJournal::complete(const std::string& device, const std::string& request,
                                  const std::string& reply) {
  std::lock_guard<std::mutex> lock(mutex_);
  if (!database_) return false;
  auto update = query(database_, "UPDATE commands SET reply=? WHERE device=? AND request=? AND reply IS NULL");
  return update && bind(update.get(), 1, reply) && bind(update.get(), 2, device) &&
      bind(update.get(), 3, request) && sqlite3_step(update.get()) == SQLITE_DONE &&
      sqlite3_changes(database_) == 1;
}

}  // namespace tile_scheduler_cpp
