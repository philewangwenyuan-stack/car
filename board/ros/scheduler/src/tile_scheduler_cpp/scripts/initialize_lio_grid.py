#!/usr/bin/env python3

import argparse
import sys

import rospy
from super_lio.srv import SetMap


def main():
    parser = argparse.ArgumentParser(description="Load the initial pcd2pgm grid map")
    parser.add_argument("--map-path", required=True)
    parser.add_argument("--map-name", required=True)
    parser.add_argument("--timeout", type=float, default=30.0)
    args, _ = parser.parse_known_args(rospy.myargv(argv=sys.argv)[1:])

    rospy.init_node("initialize_lio_grid", anonymous=False)
    service_name = "/pcd2pgm/get_pgm"
    try:
        rospy.wait_for_service(service_name, timeout=args.timeout)
        response = rospy.ServiceProxy(service_name, SetMap)(
            map_path=args.map_path,
            map_name=args.map_name,
            create_dir=False,
        )
    except (rospy.ROSException, rospy.ServiceException) as exc:
        rospy.logerr("Initial LIO grid load failed: %s", exc)
        return 1

    if not response.success:
        rospy.logerr(
            "Initial LIO grid load rejected: map_path=%s map_name=%s message=%s",
            args.map_path,
            args.map_name,
            getattr(response, "message", ""),
        )
        return 1

    rospy.loginfo(
        "Initial LIO grid loaded: map_path=%s map_name=%s full_path=%s",
        args.map_path,
        args.map_name,
        getattr(response, "full_path", ""),
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
