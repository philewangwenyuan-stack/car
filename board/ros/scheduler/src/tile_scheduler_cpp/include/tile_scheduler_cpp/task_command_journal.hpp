#pragma once

#include <mutex>
#include <string>

struct sqlite3;

namespace tile_scheduler_cpp {

class TaskCommandJournal {
 public:
  enum class Decision { Execute, Replay, Conflict, Pending, Unavailable };

  explicit TaskCommandJournal(std::string directory);
  ~TaskCommandJournal();
  Decision claim(const std::string& device, const std::string& request, const std::string& action,
                 const std::string& project, const std::string& task, std::string& reply);
  bool complete(const std::string& device, const std::string& request, const std::string& reply);

 private:
  bool open();
  const std::string directory_;
  sqlite3* database_{nullptr};
  std::mutex mutex_;
};

}  // namespace tile_scheduler_cpp
